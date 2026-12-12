package com.absinthe.libchecker.domain.statistics.reference.usecase

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.absinthe.libchecker.annotation.ACTION
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.annotation.METADATA
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.PERMISSION
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.app.model.sameInstalledVersion
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.utils.IntentFilterUtils
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.extensions.getPermissionsList
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import timber.log.Timber

class GetLibReferenceAppsUseCase(
  private val installedAppRepository: InstalledAppRepository,
  private val ruleCatalog: RuleCatalog
) {

  internal val applicationRevision get() = installedAppRepository.applicationRevision

  // Only the current collection owns the answers. Room's background feature
  // writes must not cancel an in-flight scan or replace newer display rows.
  internal fun observe(
    items: Flow<List<LCItem>>,
    name: String,
    @LibType type: Int,
    showSystemApps: Boolean
  ): Flow<Result> = flow {
    // Native libraries and action manifests need independent file revisions.
    val answers = if (type == NATIVE || type == ACTION) null else mutableMapOf<String, Membership>()
    val latest = AtomicReference<List<LCItem>>()
    items.onEach(latest::set).conflate().collect { rows ->
      answers?.keys?.retainAll(rows.mapTo(hashSetOf()) { it.packageName })
      val result = resolve(Request(rows, name, type, showSystemApps), answers)
      // Finish the scan for cache reuse, but don't publish it over a newer installation.
      val newer = latest.get()
      if (rows === newer || rows.targets(showSystemApps).sameInstallations(newer.targets(showSystemApps))) {
        emit(result)
      }
    }
  }

  private fun List<LCItem>.targets(showSystemApps: Boolean) = if (showSystemApps) this else filterNot { it.isSystem }

  private fun List<LCItem>.sameInstallations(other: List<LCItem>): Boolean {
    if (size != other.size) return false
    val byName = other.associateBy { it.packageName }
    return all { it.sameInstallation(byName[it.packageName]) }
  }

  private fun LCItem.sameInstallation(item: LCItem?) = item != null && installedTime == item.installedTime && lastUpdatedTime == item.lastUpdatedTime &&
    versionCode == item.versionCode && isArchived == item.isArchived && isSystem == item.isSystem

  private class Membership(val row: LCItem, val matched: Boolean)

  suspend operator fun invoke(request: Request): Result = resolve(request, null)

  private suspend fun resolve(request: Request, answers: MutableMap<String, Membership>?): Result {
    val filteredTargets = request.items.targets(request.showSystemApps)

    val coroutineContext = currentCoroutineContext()
    val actionTargets = mutableMapOf<String, ActionTarget>()
    val resultItems = if (request.knownMatches) {
      if (request.type == ACTION) {
        filteredTargets.forEach { item ->
          coroutineContext.ensureActive()
          item.resolveActionTarget(request.name, coroutineContext::ensureActive, knownMatch = true)?.let {
            actionTargets[item.packageName] = it
          }
        }
      }
      filteredTargets
    } else {
      val result = mutableListOf<LCItem>()
      for (item in filteredTargets) {
        coroutineContext.ensureActive()
        if (item.references(request.name, request.type, actionTargets, answers, coroutineContext::ensureActive)) {
          result.add(item)
        }
      }
      result
    }

    coroutineContext.ensureActive()
    return Result(resultItems, actionTargets)
  }

  private fun LCItem.references(
    name: String,
    @LibType type: Int,
    actionTargets: MutableMap<String, ActionTarget>,
    answers: MutableMap<String, Membership>?,
    checkCancelled: () -> Unit
  ): Boolean {
    return when (type) {
      NATIVE -> hasNativeReference(name, checkCancelled)

      SERVICE, ACTIVITY, RECEIVER, PROVIDER, PERMISSION, METADATA -> hasPackageReference(name, type, answers)

      ACTION -> {
        val target = resolveActionTarget(name, checkCancelled)
        if (target != null) {
          actionTargets[packageName] = target
          true
        } else {
          false
        }
      }

      else -> false
    }
  }

  // PackageManager may already have advanced while Room is still displaying the previous version.
  private fun LCItem.referenceInfo(flags: Int = 0): PackageInfo? = installedAppRepository.getPackageInfo(packageName, flags)
    ?.takeIf { it.applicationInfo != null && it.sameInstalledVersion(this) }

  private fun LCItem.hasNativeReference(name: String, checkCancelled: () -> Unit): Boolean {
    return runCatching {
      val packageInfo = referenceInfo() ?: return@runCatching false
      val nativeLibNames = NativeLibraryAnalyzer.getNativeDirLibs(packageInfo, checkCancelled = checkCancelled).map { it.name }
      name in nativeLibNames && ruleCatalog.checkNativeLibValidations(
        AnalysisSource.Installed(packageInfo),
        listOf(name),
        nativeLibNames,
        checkCancelled
      )[name] == true
    }.onFailure {
      if (it is CancellationException) throw it
      Timber.e(it)
    }.getOrDefault(false)
  }

  private fun LCItem.hasPackageReference(name: String, @LibType type: Int, answers: MutableMap<String, Membership>?): Boolean {
    val previous = answers?.get(packageName)
    if (previous != null && previous.row.sameInstallation(this)) return previous.matched
    answers?.remove(packageName)
    val flags = when (type) {
      PERMISSION -> PackageManager.GET_PERMISSIONS
      METADATA -> PackageManager.GET_META_DATA
      else -> PackageUtils.getComponentPackageInfoFlag(type)
    }
    return runCatching {
      val info = referenceInfo(flags) ?: return@runCatching false
      val matched = when (type) {
        PERMISSION -> name in info.getPermissionsList()
        METADATA -> info.applicationInfo?.metaData?.containsKey(name) == true
        else -> name in PackageUtils.getComponentStringList(info, type, false)
      }
      if (answers != null) {
        answers[packageName] = Membership(this, matched)
      }
      matched
    }.getOrElseRecoverable {
      Timber.e(it, "Failed to retrieve package info for $packageName")
      false
    }
  }

  private fun LCItem.resolveActionTarget(actionName: String, checkCancelled: () -> Unit, knownMatch: Boolean = false): ActionTarget? {
    return runCatching {
      // Only need installed paths, not metadata or a frozen app's reconstructed archive.
      val info = installedAppRepository.getPackageInfo(packageName, resolveFrozenArchiveInfo = false) ?: return null
      if (!knownMatch && !info.sameInstalledVersion(this)) return null
      IntentFilterUtils.readComponents(info, checkCancelled)
        .firstOrNull { actionName in it.actions }
        ?.let { ActionTarget(it.className, it.type) }
    }.onFailure {
      if (it is CancellationException) throw it
      Timber.e(it, "Failed to parse intent filters for $packageName")
    }.getOrNull()
  }

  data class Request(
    val items: List<LCItem>,
    val name: String,
    @LibType val type: Int,
    val showSystemApps: Boolean,
    val knownMatches: Boolean = false
  )

  data class Result(
    val items: List<LCItem>,
    val actionTargets: Map<String, ActionTarget>
  )

  data class ActionTarget(
    val name: String,
    @LibType val type: Int
  )
}
