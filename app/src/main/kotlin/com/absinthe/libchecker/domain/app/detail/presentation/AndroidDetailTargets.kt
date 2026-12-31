package com.absinthe.libchecker.domain.app.detail.presentation

import android.content.pm.PackageInfo
import android.net.Uri
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.app.detail.header.ArchiveHeaderIdentity
import com.absinthe.libchecker.domain.app.detail.insight.ResolveLibraryInsightUseCase
import com.absinthe.libchecker.domain.app.detail.packageinfo.GetAppDetailPackageUseCase
import com.absinthe.libchecker.domain.app.packageinfo.ArchivePackage
import com.absinthe.libchecker.domain.app.packageinfo.PrepareApkAnalysisPackageUseCase
import com.absinthe.libchecker.domain.app.packageinfo.releaseApkAnalysisCache
import com.absinthe.libchecker.domain.app.packageinfo.retainApkAnalysisCache
import com.absinthe.libchecker.utils.extensions.sha256
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Acquires Android inputs. The detail host owns one active session and at most one bundle parent. */
internal class AndroidDetailTargets(
  private val scope: CoroutineScope,
  private val detailPackageLoader: DetailPackageLoader,
  private val detailPresentationLoader: DetailPresentationLoader,
  private val insights: ResolveLibraryInsightUseCase,
  private val onReplace: (AndroidDetailSession) -> Unit
) : AutoCloseable {
  var session = AndroidDetailSession(scope, 0, null)
    private set
  private val analysisId get() = session.id
  private val packageState get() = session.packageState
  private val analysis = MutableStateFlow<DetailAnalysisState>(DetailAnalysisState.Idle)
  val analysisState = analysis.asStateFlow()
  private val boundInsight = MutableStateFlow<LibraryInsightTarget?>(null)
  val insightTarget = boundInsight.asStateFlow()
  private var bundleArchiveParent: BundleArchiveParent? = null

  // Dialog collectors stay attached across analysis replacements.
  private val displayedPackage = MutableStateFlow<PackageInfo?>(null)
  val packageInfoStateFlow = displayedPackage.asStateFlow()
  internal val requestedPackageSource get() = session.target?.source

  internal val loadedPackageSource: String?
    get() = requestedPackageSource.takeIf { packageInfoStateFlow.value != null }

  private fun beginPackageLoad(next: DetailAnalysisTarget, archiveDisplayName: String? = null): Long {
    val previous = session
    session = AndroidDetailSession(scope, previous.id + 1, next, archiveDisplayName)
    boundInsight.value = null
    displayedPackage.value = null
    previous.close()
    onReplace(session)
    analysis.value = DetailAnalysisState.Loading(next)
    return analysisId
  }

  internal fun initPackageInfo(pi: PackageInfo) {
    packageState.packageInfo = pi
    boundInsight.value = insights.bind(session, pi)
    displayedPackage.value = pi
  }

  private fun ready(target: DetailAnalysisTarget, info: PackageInfo) {
    initPackageInfo(info)
    analysis.value = DetailAnalysisState.Ready(target, session.id, packageState.packageName())
  }

  fun loadAppDetailPackage(packageName: String, attach: Boolean = false) {
    val next = DetailAnalysisTarget.Installed(packageName)
    if (attach && session.canAttach(next)) return
    val id = beginPackageLoad(next)
    // A fast PM miss can complete inline on Main.immediate and finish the host
    // before a later request in the same callback replaces this session.
    session.scope.launch(Dispatchers.Main) {
      val result = detailPackageLoader.loadAppDetailPackage(packageName)
      ensureActive()
      if (analysisId != id) return@launch
      publishInstalled(next, result)
    }
  }

  // Owned by the visible host. The session guards the read against a concurrent
  // target switch, including A -> B -> A, without retaining the Activity.
  internal suspend fun refreshInstallation(beforeReload: () -> Unit) {
    val owner = session
    val target = owner.target as? DetailAnalysisTarget.Installed ?: return
    val loaded = analysisState.first { owner !== session || it !is DetailAnalysisState.Loading }
    if (owner !== session || loaded !is DetailAnalysisState.Ready) return
    val result = owner.read { detailPackageLoader.replacementFor(owner.packageState.packageInfo) } ?: return
    if (owner !== session || analysisState.value !== loaded) return
    beforeReload()
    beginPackageLoad(target)
    publishInstalled(target, result)
  }

  private fun publishInstalled(target: DetailAnalysisTarget.Installed, result: GetAppDetailPackageUseCase.Result) {
    when (result) {
      is GetAppDetailPackageUseCase.Result.Available -> ready(target, result.packageInfo)
      GetAppDetailPackageUseCase.Result.Archived -> analysis.value = DetailAnalysisState.Failed(target, DetailAnalysisState.Failure.ARCHIVED)
      GetAppDetailPackageUseCase.Result.NotFound -> analysis.value = DetailAnalysisState.Failed(target, DetailAnalysisState.Failure.NOT_FOUND)
    }
  }

  fun loadApkAnalysisPackage(cacheDir: File, uri: Uri, displayName: String? = null, attach: Boolean = false) {
    val source = uri.toString()
    val next = DetailAnalysisTarget.Archive(source)
    if (attach && session.canAttach(next)) {
      val file = session.archive?.file ?: return
      val ready = analysis.value as? DetailAnalysisState.Ready ?: return
      val info = packageState.packageInfo
      // Defer consumption of the restored page until the prepared files are validated.
      analysis.value = DetailAnalysisState.Loading(next)
      session.scope.launch {
        val valid = withContext(Dispatchers.IO) {
          val app = info.applicationInfo
          file.isFile && app?.sourceDir?.let { File(it).isFile } == true &&
            app.splitSourceDirs.orEmpty().all { File(it).isFile }
        }
        if (!isActive || info !== packageInfoStateFlow.value) return@launch
        if (valid) {
          analysis.value = ready
        } else {
          retainBundleArchiveParent()
          loadApkAnalysisPackage(cacheDir, uri, displayName)
        }
      }
      return
    }
    val parent = bundleArchiveParent?.takeIf { it.source == source }
    val id = beginPackageLoad(next, parent?.displayName ?: displayName)
    // Both copying a member and reparsing a retained parent can outlive navigation.
    val parentRead = bundleArchiveParent?.prepared?.file?.retainApkAnalysisCache()
    session.scope.launch {
      val result = detailPackageLoader.prepareApkAnalysisPackage(cacheDir, uri, parent?.prepared)
      if (!isActive || id != analysisId) {
        if (result.file != parent?.prepared?.file) result.file?.releaseApkAnalysisCache()
        return@launch
      }
      val reusedParent = parent != null && result.file == parent.prepared.file
      if (parent != null) {
        bundleArchiveParent = null
        if (!reusedParent) parent.prepared.file.releaseApkAnalysisCache()
      }
      // Take ownership before the next suspension, even if no Activity is collecting.
      session.ownArchive(result.file?.let(::AndroidArchive))
      if (result is PrepareApkAnalysisPackageUseCase.Result.Available) {
        val identity = parent?.identity?.takeIf { reusedParent } ?: detailPresentationLoader.loadArchiveIdentity(result.packageInfo, result.archive.source)
        ensureActive()
        packageState.source = result.archive.source
        packageState.unresolvedComponentFlags = result.archive.unresolvedFlags
        packageState.archiveIdentity = identity
        ready(next, result.packageInfo)
      } else {
        val reason = if (result == PrepareApkAnalysisPackageUseCase.Result.NotEnoughStorage) {
          DetailAnalysisState.Failure.STORAGE
        } else {
          DetailAnalysisState.Failure.UNREADABLE
        }
        analysis.value = DetailAnalysisState.Failed(next, reason)
      }
    }.invokeOnCompletion { parentRead?.close() }
  }

  override fun close() {
    session.close()
    discardBundleParent()
  }

  private data class BundleArchiveParent(
    val source: String,
    val prepared: PrepareApkAnalysisPackageUseCase.Result.Available,
    val identity: ArchiveHeaderIdentity?,
    val displayName: String?
  )

  internal fun retainBundleArchiveParent() {
    if (!packageState.isApk || bundleArchiveParent != null) return
    val info = packageInfoStateFlow.value ?: return
    val source = loadedPackageSource ?: return
    val file = session.detachArchive()?.file ?: return
    bundleArchiveParent = BundleArchiveParent(
      source = source,
      prepared = PrepareApkAnalysisPackageUseCase.Result.Available(file, ArchivePackage(info, packageState.unresolvedComponentFlags, packageState.analysisSource() as AnalysisSource.Archive)),
      identity = packageState.archiveIdentity,
      displayName = packageState.archiveDisplayName
    )
  }

  internal fun discardBundleParent() {
    bundleArchiveParent?.prepared?.file?.releaseApkAnalysisCache()
    bundleArchiveParent = null
  }

  fun loadApkPreview(url: String, attach: Boolean = false) {
    val next = DetailAnalysisTarget.Preview("preview:${url.toByteArray().sha256()}")
    if (attach && session.canAttach(next)) return
    val id = beginPackageLoad(next)
    session.scope.launch {
      val result = detailPackageLoader.getApkPreviewInfo(url)
      ensureActive()
      if (analysisId != id) return@launch
      val preview = result.getOrNull()
      if (preview == null) {
        analysis.value = DetailAnalysisState.Failed(next, DetailAnalysisState.Failure.PREVIEW)
      } else {
        packageState.apkPreviewInfo = preview
        // Legacy detail widgets require a PackageInfo even for metadata-only previews.
        ready(next, PackageInfo())
      }
    }
  }
}
