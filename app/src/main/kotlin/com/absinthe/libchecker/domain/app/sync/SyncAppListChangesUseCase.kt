package com.absinthe.libchecker.domain.app.sync

import android.content.pm.PackageInfo
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.list.AppListItemFactory
import com.absinthe.libchecker.domain.app.model.PackageChangeState
import com.absinthe.libchecker.domain.app.repository.AppListRepository
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.extensions.getVersionCode
import com.absinthe.libchecker.utils.extensions.isArchivedPackage
import com.absinthe.libraries.utils.manager.TimeRecorder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import timber.log.Timber

class SyncAppListChangesUseCase(
  private val installedAppRepository: InstalledAppRepository,
  private val appListRepository: AppListRepository,
  private val appListItemFactory: AppListItemFactory
) {

  suspend operator fun invoke(request: Request): Result {
    Timber.d("Request change: START")
    val timeRecorder = TimeRecorder()
    timeRecorder.start()

    return try {
      when (request) {
        is Request.ApplyPackageChanges -> syncChangedPackages(request.changes)
        Request.RefreshAll -> refreshAll(appListRepository.getItems())
      }
    } finally {
      timeRecorder.end()
      Timber.d("Request change: END, $timeRecorder")
    }
  }

  private suspend fun syncChangedPackages(changes: List<PackageChangeState>): Result {
    val applications = installedAppRepository.getApplicationMap()
    val updates = mutableListOf<LCItem>()
    val replacements = mutableSetOf<String>()
    val removed = mutableListOf<String>()
    for (change in changes.latestByPackage()) {
      if (!currentCoroutineContext().isActive) return Result.Canceled
      val name = change.packageName
      if (change is PackageChangeState.Removed) {
        removed.add(name)
      } else {
        val info = applications[name] ?: continue
        runCatching {
          updates += appListItemFactory.create(info, true)
          if (change is PackageChangeState.Replaced) replacements += name
        }.getOrElseRecoverable {
          Timber.e(it, "requestChange: $name")
        }
      }
    }
    if (updates.isEmpty() && removed.isEmpty()) return Result.NoChanges
    appListRepository.applyPackageChanges(updates, removed)
    return Result.Changed(replacements)
  }

  private suspend fun refreshAll(currentItems: List<LCItem>): Result {
    val dbItemMap = currentItems.associateBy { it.packageName }
    var applications = installedAppRepository.getApplicationMap(true)

    /*
     * The application list returned with a probability only contains system applications.
     * When the difference is greater than a certain threshold, we re-request the list.
     */
    if (hasLargeApplicationDiff(applications, dbItemMap)) {
      Timber.w("Request change canceled because of large diff, re-request appMap")
      applications = installedAppRepository.getApplicationMap(true)
    }

    val toInsert = mutableListOf<LCItem>()
    for (packageInfo in applications.values) {
      if (packageInfo.packageName in dbItemMap) continue
      if (!currentCoroutineContext().isActive) return Result.Canceled

      runCatching {
        toInsert.add(appListItemFactory.create(packageInfo, true))
      }.getOrElseRecoverable { e ->
        Timber.e(e, "requestChange: ${packageInfo.packageName}")
      }
    }

    val toDelete = mutableListOf<String>()
    for (packageName in dbItemMap.keys) {
      if (packageName in applications) continue
      if (!currentCoroutineContext().isActive) return Result.Canceled

      toDelete.add(packageName)
    }

    val toUpdate = mutableListOf<LCItem>()
    for (packageInfo in applications.values) {
      val dbItem = dbItemMap[packageInfo.packageName] ?: continue
      if (!isItemOutdated(packageInfo, dbItem)) continue
      if (!currentCoroutineContext().isActive) return Result.Canceled

      runCatching {
        toUpdate.add(appListItemFactory.create(packageInfo, true))
      }.getOrElseRecoverable { e ->
        Timber.e(e, "requestChange: ${packageInfo.packageName}")
      }
    }

    if (!currentCoroutineContext().isActive) return Result.Canceled
    if (toInsert.isEmpty() && toDelete.isEmpty() && toUpdate.isEmpty()) return Result.NoChanges
    appListRepository.applyFullRefresh(toInsert, toDelete, toUpdate)
    val replacements = toUpdate.filter { item ->
      val old = dbItemMap.getValue(item.packageName)
      item.versionCode != old.versionCode || item.installedTime != old.installedTime || item.lastUpdatedTime != old.lastUpdatedTime
    }.mapTo(mutableSetOf()) { it.packageName }
    return Result.Changed(replacements)
  }

  private fun hasLargeApplicationDiff(
    applications: Map<String, PackageInfo>,
    dbItemMap: Map<String, LCItem>
  ): Boolean {
    return applications.keys.count { it !in dbItemMap } > LARGE_DIFF_THRESHOLD ||
      dbItemMap.keys.count { it !in applications } > LARGE_DIFF_THRESHOLD
  }

  private fun isItemOutdated(packageInfo: PackageInfo, dbItem: LCItem): Boolean {
    return dbItem.versionCode != packageInfo.getVersionCode() ||
      dbItem.isArchived != packageInfo.isArchivedPackage() ||
      packageInfo.firstInstallTime != dbItem.installedTime ||
      packageInfo.lastUpdateTime != dbItem.lastUpdatedTime ||
      dbItem.lastUpdatedTime == 0L
  }

  private fun List<PackageChangeState>.latestByPackage(): List<PackageChangeState> {
    if (size < 2) {
      return this
    }
    return asReversed().distinctBy { it.packageName }.asReversed()
  }

  sealed class Request {
    data class ApplyPackageChanges(val changes: List<PackageChangeState>) : Request()
    data object RefreshAll : Request()
  }

  sealed interface Result {
    data class Changed(val replacements: Set<String> = emptySet()) : Result
    data object NoChanges : Result
    data object Canceled : Result
  }

  private companion object {
    const val LARGE_DIFF_THRESHOLD = 30
  }
}
