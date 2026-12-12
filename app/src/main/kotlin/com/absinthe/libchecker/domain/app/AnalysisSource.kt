package com.absinthe.libchecker.domain.app

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.domain.app.buildmetadata.evidenceSplits
import com.absinthe.libchecker.domain.app.packageinfo.ArchiveDeclarations
import com.absinthe.libchecker.utils.FreezeUtils
import com.absinthe.libchecker.utils.apk.ApkSetIdentity
import com.absinthe.libchecker.utils.apk.ArtifactRevision
import com.absinthe.libchecker.utils.apk.readApkIdentity
import com.absinthe.libchecker.utils.apk.resolveApksSplitNames
import com.absinthe.libchecker.utils.dex.DexArchiveScanner
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import java.io.File

internal class ResolvedApks(
  val revision: ArtifactRevision,
  val files: List<File>,
  val complete: Boolean,
  val splitNames: Array<String>?,
  // A known foreign or duplicate member is excluded. An unreadable member, in
  // contrast, leaves the coverage of an archive comparison unknown.
  val selectionKnown: Boolean
) {
  val splits = files.drop(1).map(File::getPath)

  // Resource loading follows both path arrays. Never mutate the original
  // candidate list: missing or invalid members may be repaired before a retry.
  fun forResources(app: ApplicationInfo): ApplicationInfo {
    if (app.splitSourceDirs.orEmpty().asList() == splits && app.splitPublicSourceDirs.orEmpty().asList() == splits) return app
    return ApplicationInfo(app).apply {
      splitSourceDirs = splits.toTypedArray()
      splitPublicSourceDirs = splitSourceDirs
    }
  }
}

sealed class AnalysisSource(val info: PackageInfo) {
  class Installed(info: PackageInfo) : AnalysisSource(info)
  class Archive(info: PackageInfo) : AnalysisSource(info) {
    internal val declarations by lazy { ArchiveDeclarations(info) }
  }
  class Preview(info: PackageInfo) : AnalysisSource(info)

  private var cachedApks: ResolvedApks? = null

  // Keep the revision of ALL candidates, not just accepted ones: a repaired or
  // replaced member must participate in the next decision. No ZIP handle escapes.
  @Synchronized
  internal fun resolveApks(
    checkCancelled: () -> Unit,
    readIdentity: (File) -> Map<String, String> = { file -> ZipFileCompat(file).use { it.readApkIdentity() } }
  ): ResolvedApks {
    checkCancelled()
    val base = info.applicationInfo?.sourceDir?.takeUnless { this is Preview }?.let(::File)
    val candidates = if (base == null) emptyList() else listOf(base) + info.evidenceSplits(this is Installed, preserveOrder = true)
    val revision = ArtifactRevision.capture(info.lastUpdateTime, candidates)
    cachedApks?.takeIf { it.revision == revision }?.let { return it }
    var splitNames: Array<String>? = null
    var identitiesRead = true
    val files = if (candidates.size < 2 || trustedInstallation()) {
      candidates
    } else {
      val identity = runCatching { readIdentity(candidates.first()) }.getOrElseRecoverable { emptyMap() }
      identitiesRead = identity["package"] == info.packageName && "split" !in identity
      val members = ApkSetIdentity(info.packageName, identity)
      val selected = mutableMapOf<File, String>()
      for (file in candidates.drop(1).sorted()) {
        checkCancelled()
        runCatching {
          val split = readIdentity(file)
          if (split["package"].isNullOrBlank() || split["split"].isNullOrBlank()) identitiesRead = false
          if (members.accept(split)) selected[file] = split.getValue("split")
        }.getOrElseRecoverable { identitiesRead = false }
      }
      candidates.filter { it == base || it in selected }.also {
        splitNames = resolveApksSplitNames(it.drop(1), selected::get)
      }
    }
    checkCancelled()
    val selectionKnown = identitiesRead && revision.isCurrent()
    val complete = files.size == candidates.size && selectionKnown
    return ResolvedApks(revision, files, complete, splitNames, selectionKnown).also { if (complete) cachedApks = it }
  }

  // PackageManager already verified installed splits. Recovery from a frozen
  // installation directory and all external archives require explicit checks.
  internal fun trustedInstallation(): Boolean {
    if (this !is Installed) return false
    val app = info.applicationInfo ?: return false
    return app.uid > 0 && app.flags and ApplicationInfo.FLAG_INSTALLED != 0 && !FreezeUtils.isAppFrozen(app)
  }

  fun findClasses(patterns: Set<String>, checkCancelled: () -> Unit, onIncomplete: () -> Unit): Set<String> {
    if (this is Preview || patterns.isEmpty()) return emptySet()
    val path = info.applicationInfo?.sourceDir ?: run {
      onIncomplete()
      return emptySet()
    }
    val found = mutableSetOf<String>()
    fun scan(zip: IZipFile, remaining: List<String>) {
      found += DexArchiveScanner.scanDexClasses(zip, remaining, hasAny = false, checkCancelled = checkCancelled, onFailure = { onIncomplete() })
    }
    runCatching {
      checkCancelled()
      ZipFileCompat(File(path)).use { base ->
        scan(base, patterns.toList())
        if (found.containsAll(patterns)) return@use
        val members = resolveApks(checkCancelled)
        if (!members.complete) onIncomplete()
        for (file in members.files.drop(1)) {
          if (found.containsAll(patterns)) break
          checkCancelled()
          runCatching {
            ZipFileCompat(file).use { split -> scan(split, patterns.filterNot(found::contains)) }
          }.getOrElseRecoverable { onIncomplete() }
        }
        if (!members.revision.isCurrent()) onIncomplete()
      }
    }.getOrElseRecoverable { onIncomplete() }
    return found
  }
}
