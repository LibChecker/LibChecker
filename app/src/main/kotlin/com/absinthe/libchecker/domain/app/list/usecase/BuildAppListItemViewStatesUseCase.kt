package com.absinthe.libchecker.domain.app.list.usecase

import android.content.Context
import android.content.pm.PackageInfo
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.list.TRACE_APP_LIST_CREATE_ITEM_VIEW_STATES
import com.absinthe.libchecker.domain.app.list.TRACE_APP_LIST_ITEM_VIEW_STATES
import com.absinthe.libchecker.domain.app.list.TRACE_APP_LIST_PACKAGE_STATES
import com.absinthe.libchecker.domain.app.list.model.AppListItemIconDisplay
import com.absinthe.libchecker.domain.app.list.model.AppListItemViewState
import com.absinthe.libchecker.domain.app.list.traceAppListSection
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.utils.traceSuspendSection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class BuildAppListItemViewStatesUseCase(
  private val context: Context,
  private val getAppListPackageStatesUseCase: GetAppListPackageStatesUseCase,
  private val installedAppRepository: InstalledAppRepository,
  private val createIcon: (String, PackageInfo) -> AppListItemIconDisplay? = { name, info ->
    AppListItemIconDisplay.create(context, name, info)
  }
) {

  fun createPackageStateSnapshot(): GetAppListPackageStatesUseCase.PackageStateSnapshot {
    return getAppListPackageStatesUseCase.createSnapshot()
  }

  internal fun prepareIcons(
    items: List<LCItem>,
    snapshot: GetAppListPackageStatesUseCase.PackageStateSnapshot
  ): Map<String, AppListItemIconDisplay> = buildMap {
    for (item in items) {
      val name = item.packageName
      val info = snapshot.packageInfo(name) ?: continue
      if (info.applicationInfo == null) continue
      createIcon(name, info)?.let { put(name, it) }
    }
  }

  suspend operator fun invoke(request: Request): Map<String, AppListItemViewState> = withContext(Dispatchers.IO) {
    traceSuspendSection(TRACE_APP_LIST_ITEM_VIEW_STATES) {
      val packageStates = traceSuspendSection(TRACE_APP_LIST_PACKAGE_STATES) {
        getAppListPackageStatesUseCase(request.items, request.packageStateSnapshot)
      }
      val apexPackageNames = installedAppRepository.getApexPackageNames()
      traceAppListSection(TRACE_APP_LIST_CREATE_ITEM_VIEW_STATES) {
        request.items.associateBy(
          keySelector = { it.packageName },
          valueTransform = { item ->
            val name = item.packageName
            val state = packageStates.getValue(name)
            val icon = state.packageInfo?.let { info ->
              request.pendingIcons[name]?.takeIf { it.packageInfo === info } ?: createIcon(name, info)
            }
            AppListItemViewState.create(
              context = context,
              item = item,
              packageState = state,
              icon = icon,
              options = request.options,
              isApexPackage = item.packageName in apexPackageNames
            )
          }
        )
      }
    }
  }

  data class Request(
    val items: List<LCItem>,
    val options: Int,
    val packageStateSnapshot: GetAppListPackageStatesUseCase.PackageStateSnapshot? = null,
    val pendingIcons: Map<String, AppListItemIconDisplay> = emptyMap()
  )
}
