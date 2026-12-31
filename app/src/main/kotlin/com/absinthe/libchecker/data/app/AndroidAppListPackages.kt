package com.absinthe.libchecker.data.app

import android.content.Context
import android.content.pm.PackageInfo
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.app.list.AndroidAppListIcon
import com.absinthe.libchecker.domain.app.list.AndroidAppListRows
import com.absinthe.libchecker.domain.app.list.TRACE_APP_LIST_GET_APPLICATION_MAP
import com.absinthe.libchecker.domain.app.list.TRACE_APP_LIST_RESOLVE_PACKAGE_STATES
import com.absinthe.libchecker.domain.app.list.model.AppListEntry
import com.absinthe.libchecker.domain.app.list.model.AppListItemIconDisplay
import com.absinthe.libchecker.domain.app.list.usecase.AppListPackages
import com.absinthe.libchecker.domain.app.list.usecase.AppListRowFactory
import com.absinthe.libchecker.domain.app.model.sameInstalledVersion
import com.absinthe.libchecker.domain.app.packageinfo.InstalledPackageState
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.app.repository.PackageListLoadException
import com.absinthe.libchecker.utils.FreezeUtils
import com.absinthe.libchecker.utils.extensions.isPreinstalled
import com.absinthe.libchecker.utils.traceSection
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

internal class AndroidAppListPackages(
  private val context: Context,
  private val installed: InstalledAppRepository,
  private val createIcon: (String, PackageInfo) -> AndroidAppListIcon? = { name, info ->
    AndroidAppListIcon.create(context, name, info)
  }
) {
  fun snapshot(): AppListPackages = Snapshot(
    traceSection(TRACE_APP_LIST_GET_APPLICATION_MAP) {
      try {
        installed.getApplicationMap()
      } catch (_: PackageListLoadException) {
        emptyMap()
      }
    }
  )

  private inner class Snapshot(private val packages: Map<String, PackageInfo>) : AppListPackages {
    // Negative fallbacks also belong to this generation. A stale framework entry must
    // not reappear in prefetch or rendering after the filter resolved a replacement.
    private val fallbacks = ConcurrentHashMap<String, InstalledPackageState>()

    private fun lookup(name: String) = fallbacks.getOrPut(name) { installed.getPackageState(name) }

    private fun info(name: String): PackageInfo? {
      fallbacks[name]?.let { return it.packageInfo }
      return packages[name]
    }

    override fun isPreinstalled(item: AppListEntry): Boolean {
      val current = packages[item.packageName]?.takeIf { it.sameInstalledVersion(item) }
        ?: lookup(item.packageName).packageInfo
      return current?.isPreinstalled() == true
    }

    override fun previewIcon(name: String): AppListItemIconDisplay? {
      val info = info(name) ?: return null
      if (info.applicationInfo == null) return null
      return createIcon(name, info)
    }

    override fun canReuse(item: AppListEntry, icon: AppListItemIconDisplay): Boolean {
      val old = (icon as? AndroidAppListIcon)?.packageInfo ?: return false
      return old === info(item.packageName) && old.sameInstalledVersion(item)
    }

    private fun state(name: String): InstalledPackageState {
      if (name == Constants.EXAMPLE_PACKAGE) return InstalledPackageState(null, false)
      fallbacks[name]?.let { return it }
      val info = packages[name] ?: return lookup(name)
      return InstalledPackageState(info, info.applicationInfo?.let(FreezeUtils::isAppFrozen) ?: true)
    }

    override suspend fun prepare(options: Int, eager: List<AppListEntry>): AppListRowFactory {
      val states = if (eager.isEmpty()) {
        null
      } else {
        traceSection(TRACE_APP_LIST_RESOLVE_PACKAGE_STATES) {
          eager.associateBy(
            keySelector = { it.packageName },
            valueTransform = { item ->
              coroutineContext.ensureActive()
              state(item.packageName)
            }
          )
        }
      }
      val apex = installed.getApexPackageNames()
      return AppListRowFactory { item, pending ->
        val name = item.packageName
        val state = states?.getValue(name) ?: state(name)
        val icon = state.packageInfo?.let { info ->
          (pending as? AndroidAppListIcon)?.takeIf { it.packageInfo === info } ?: createIcon(name, info)
        }
        AndroidAppListRows.create(context, item, state, icon, options, isApexPackage = name in apex)
      }
    }
  }
}
