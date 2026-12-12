package com.absinthe.libchecker.domain.app.list.usecase

import android.content.pm.PackageInfo
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.list.TRACE_APP_LIST_GET_APPLICATION_MAP
import com.absinthe.libchecker.domain.app.list.TRACE_APP_LIST_RESOLVE_PACKAGE_STATES
import com.absinthe.libchecker.domain.app.list.model.InstalledPackageState
import com.absinthe.libchecker.domain.app.list.traceAppListSection
import com.absinthe.libchecker.domain.app.model.sameInstalledVersion
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.app.repository.PackageListLoadException
import com.absinthe.libchecker.utils.FreezeUtils
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

class GetAppListPackageStatesUseCase(
  private val installedAppRepository: InstalledAppRepository
) {

  fun createSnapshot(): PackageStateSnapshot {
    return PackageStateSnapshot(
      applicationMap = traceAppListSection(TRACE_APP_LIST_GET_APPLICATION_MAP) {
        runCatching {
          installedAppRepository.getApplicationMap()
        }.getOrElse { failure ->
          if (failure !is PackageListLoadException) throw failure
          emptyMap()
        }
      }
    )
  }

  suspend operator fun invoke(
    items: List<LCItem>,
    snapshot: PackageStateSnapshot? = null
  ): Map<String, InstalledPackageState> {
    if (items.isEmpty()) {
      return emptyMap()
    }
    val packages = snapshot ?: createSnapshot()
    return traceAppListSection(TRACE_APP_LIST_RESOLVE_PACKAGE_STATES) {
      items.associateBy(
        keySelector = { it.packageName },
        valueTransform = { item ->
          coroutineContext.ensureActive()
          packages.state(item.packageName, installedAppRepository)
        }
      )
    }
  }

  class PackageStateSnapshot internal constructor(
    private val applicationMap: Map<String, PackageInfo>
  ) {
    // Filtering precedes both rendering passes. Keep even negative fallback results local
    // to this request so icons, metadata and the filter see the same installation.
    private val fallbacks = ConcurrentHashMap<String, InstalledPackageState>()

    internal fun frameworkInfo(item: LCItem, installed: InstalledAppRepository): PackageInfo? {
      val info = applicationMap[item.packageName]
      if (info != null && info.sameInstalledVersion(item)) return info
      return fallbacks.getOrPut(item.packageName) { installed.getPackageState(item.packageName) }.packageInfo
    }

    internal fun packageInfo(name: String): PackageInfo? {
      fallbacks[name]?.let { return it.packageInfo }
      return applicationMap[name]
    }

    internal fun state(name: String, installed: InstalledAppRepository): InstalledPackageState {
      if (name == Constants.EXAMPLE_PACKAGE) return InstalledPackageState(packageInfo = null, isFrozen = false)
      fallbacks[name]?.let { return it }
      val info = applicationMap[name] ?: return fallbacks.getOrPut(name) { installed.getPackageState(name) }
      return InstalledPackageState(info, info.applicationInfo?.let(FreezeUtils::isAppFrozen) ?: true)
    }
  }
}
