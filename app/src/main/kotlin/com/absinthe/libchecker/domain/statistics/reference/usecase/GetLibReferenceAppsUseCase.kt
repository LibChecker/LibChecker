package com.absinthe.libchecker.domain.statistics.reference.usecase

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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow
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
    items.conflate().collect { rows ->
      answers?.keys?.retainAll(rows.mapTo(hashSetOf()) { it.packageName })
      emit(resolve(Request(rows, name, type, showSystemApps), answers))
    }
  }

  private class Membership(val row: LCItem, val matched: Boolean) {
    fun appliesTo(item: LCItem) = row.installedTime == item.installedTime && row.lastUpdatedTime == item.lastUpdatedTime &&
      row.versionCode == item.versionCode && row.isArchived == item.isArchived && row.isSystem == item.isSystem
  }

  suspend operator fun invoke(request: Request): Result = resolve(request, null)

  private suspend fun resolve(request: Request, answers: MutableMap<String, Membership>?): Result {
    val filteredTargets = if (request.showSystemApps) {
      request.items
    } else {
      request.items.filter { !it.isSystem }
    }

    val coroutineContext = currentCoroutineContext()
    val actionTargets = mutableMapOf<String, ActionTarget>()
    val resultItems = if (request.knownMatches) {
      if (request.type == ACTION) {
        filteredTargets.forEach { item ->
          coroutineContext.ensureActive()
          resolveActionTarget(item.packageName, request.name)?.let {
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
        val target = resolveActionTarget(packageName, name)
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

  private fun LCItem.hasNativeReference(name: String, checkCancelled: () -> Unit): Boolean {
    return runCatching {
      val packageInfo = installedAppRepository.getPackageInfo(packageName) ?: return@runCatching false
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
    if (previous != null && previous.appliesTo(this)) return previous.matched
    answers?.remove(packageName)
    val flags = when (type) {
      PERMISSION -> PackageManager.GET_PERMISSIONS
      METADATA -> PackageManager.GET_META_DATA
      else -> PackageUtils.getComponentPackageInfoFlag(type)
    }
    return runCatching {
      val info = installedAppRepository.getPackageInfo(packageName, flags) ?: return@runCatching false
      val matched = when (type) {
        PERMISSION -> name in info.getPermissionsList()
        METADATA -> info.applicationInfo?.metaData?.containsKey(name) == true
        else -> name in PackageUtils.getComponentStringList(info, type, false)
      }
      if (answers != null && info.applicationInfo != null && info.sameInstalledVersion(this)) {
        answers[packageName] = Membership(this, matched)
      }
      matched
    }.getOrElseRecoverable {
      Timber.e(it, "Failed to retrieve package info for $packageName")
      false
    }
  }

  private fun resolveActionTarget(packageName: String, actionName: String): ActionTarget? {
    val packageInfo = installedAppRepository.getPackageInfo(packageName, PackageManager.GET_META_DATA)
      ?: return null

    return runCatching {
      IntentFilterUtils.parseComponentsFromApk(packageInfo.applicationInfo!!.sourceDir)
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
