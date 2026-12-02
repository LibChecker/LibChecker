package com.absinthe.libchecker.domain.app.list.usecase

import android.content.Context
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.list.TRACE_APP_LIST_FILTER_ITEMS
import com.absinthe.libchecker.domain.app.list.TRACE_APP_LIST_GET_CONTENT
import com.absinthe.libchecker.domain.app.list.TRACE_APP_LIST_GET_ITEMS
import com.absinthe.libchecker.domain.app.list.TRACE_APP_LIST_INITIAL_ITEM_VIEW_STATES
import com.absinthe.libchecker.domain.app.list.model.AppListItemIconDisplay
import com.absinthe.libchecker.domain.app.list.model.AppListRenderState
import com.absinthe.libchecker.domain.app.list.traceAppListSuspendSection
import com.absinthe.libchecker.domain.app.repository.AppListRepository
import com.absinthe.libchecker.domain.app.repository.AppListSettingsRepository

class GetAppListContentUseCase(
  private val context: Context,
  private val appListRepository: AppListRepository,
  private val appListSettingsRepository: AppListSettingsRepository,
  private val filterAppListItemsUseCase: FilterAppListItemsUseCase,
  private val buildAppListItemViewStatesUseCase: BuildAppListItemViewStatesUseCase
) {

  suspend operator fun invoke(request: Request): Result {
    return traceAppListSuspendSection(TRACE_APP_LIST_GET_CONTENT) {
      val dbItems = traceAppListSuspendSection(TRACE_APP_LIST_GET_ITEMS) {
        appListRepository.getItems()
      }
      if (isOnlySelfApp(dbItems)) {
        return@traceAppListSuspendSection Result.OnlySelf
      }
      val displayOptions = appListSettingsRepository.displayOptions

      val filteredItems = traceAppListSuspendSection(TRACE_APP_LIST_FILTER_ITEMS) {
        filterAppListItemsUseCase(
          FilterAppListItemsUseCase.Request(
            items = dbItems,
            options = displayOptions,
            keyword = request.keyword,
            isCurrentProcess64Bit = request.isCurrentProcess64Bit
          )
        )
      }
      val packageStateSnapshot = buildAppListItemViewStatesUseCase.createPackageStateSnapshot()
      val pendingIcons = buildMap {
        for (index in request.initialItemViewStateCount until filteredItems.size) {
          val name = filteredItems[index].packageName
          val icon = AppListItemIconDisplay.create(context, name, packageStateSnapshot.applicationMap[name])
          if (icon != null) put(name, icon)
        }
      }
      val itemViewStates = traceAppListSuspendSection(TRACE_APP_LIST_INITIAL_ITEM_VIEW_STATES) {
        buildAppListItemViewStatesUseCase(
          BuildAppListItemViewStatesUseCase.Request(
            items = filteredItems.take(request.initialItemViewStateCount),
            options = displayOptions,
            packageStateSnapshot = packageStateSnapshot
          )
        )
      }

      Result.Content(
        backingPackageNames = dbItems.mapTo(mutableSetOf()) { it.packageName },
        items = filteredItems,
        renderState = AppListRenderState(
          pendingIcons = pendingIcons,
          itemViewStates = itemViewStates,
          fallbackDisplayOptions = displayOptions,
          highlightText = request.keyword
        ),
        packageStateSnapshot = packageStateSnapshot
      )
    }
  }

  suspend fun isOnlySelfAppInDatabase(): Boolean {
    return isOnlySelfApp(appListRepository.getItems())
  }

  private fun isOnlySelfApp(items: Collection<LCItem>): Boolean {
    return items.size == 1 && items.first().packageName == context.packageName
  }

  data class Request(
    val keyword: String,
    val isCurrentProcess64Bit: Boolean,
    val initialItemViewStateCount: Int = INITIAL_ITEM_VIEW_STATE_COUNT
  )

  sealed interface Result {
    data object OnlySelf : Result

    data class Content(
      val backingPackageNames: Set<String>,
      val items: List<LCItem>,
      val renderState: AppListRenderState,
      val packageStateSnapshot: GetAppListPackageStatesUseCase.PackageStateSnapshot
    ) : Result
  }

  private companion object {
    private const val INITIAL_ITEM_VIEW_STATE_COUNT = 32
  }
}
