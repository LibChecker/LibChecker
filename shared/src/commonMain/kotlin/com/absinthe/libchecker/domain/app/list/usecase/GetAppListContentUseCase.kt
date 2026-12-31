package com.absinthe.libchecker.domain.app.list.usecase

import com.absinthe.libchecker.diagnostics.traceSuspendSection
import com.absinthe.libchecker.domain.app.list.TRACE_APP_LIST_FILTER_ITEMS
import com.absinthe.libchecker.domain.app.list.TRACE_APP_LIST_GET_CONTENT
import com.absinthe.libchecker.domain.app.list.TRACE_APP_LIST_INITIAL_ITEM_VIEW_STATES
import com.absinthe.libchecker.domain.app.list.model.AppListEntry
import com.absinthe.libchecker.domain.app.list.model.AppListRenderState
import com.absinthe.libchecker.domain.app.repository.AppListSettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

const val APP_LIST_PREFETCH_ITEMS = 4

class GetAppListContentUseCase(
  private val ownPackageName: String,
  private val isCurrentProcess64Bit: Boolean,
  private val appListSettingsRepository: AppListSettingsRepository,
  private val filterAppListItemsUseCase: FilterAppListItemsUseCase,
  private val buildAppListItemViewStatesUseCase: BuildAppListItemViewStatesUseCase
) {

  suspend operator fun invoke(request: Request): Result = withContext(Dispatchers.IO) {
    traceSuspendSection(TRACE_APP_LIST_GET_CONTENT) {
      val dbItems = request.items
      if (isOnlySelfApp(dbItems)) {
        return@traceSuspendSection Result.OnlySelf
      }
      val displayOptions = appListSettingsRepository.displayOptions
      val packageStateSnapshot = buildAppListItemViewStatesUseCase.createPackageStateSnapshot()

      val filteredItems = traceSuspendSection(TRACE_APP_LIST_FILTER_ITEMS) {
        filterAppListItemsUseCase(
          FilterAppListItemsUseCase.Request(
            items = dbItems,
            options = displayOptions,
            keyword = request.keyword,
            isCurrentProcess64Bit = isCurrentProcess64Bit,
            packageStateSnapshot = packageStateSnapshot
          )
        )
      }
      val initialCount = minOf(request.initialItemViewStateCount, filteredItems.size)
      val start = request.firstVisiblePosition.coerceIn(0, filteredItems.size - initialCount)
      val end = start + initialCount
      val adjacent = if (end == filteredItems.size) {
        filteredItems.subList(maxOf(0, start - APP_LIST_PREFETCH_ITEMS), start)
      } else {
        filteredItems.subList(end, minOf(end + APP_LIST_PREFETCH_ITEMS, filteredItems.size))
      }
      val pendingIcons = buildAppListItemViewStatesUseCase.prepareIcons(
        adjacent,
        packageStateSnapshot
      )
      val itemViewStates = traceSuspendSection(TRACE_APP_LIST_INITIAL_ITEM_VIEW_STATES) {
        buildAppListItemViewStatesUseCase(
          BuildAppListItemViewStatesUseCase.Request(
            items = filteredItems.subList(start, end),
            options = displayOptions,
            packageStateSnapshot = packageStateSnapshot
          )
        )
      }

      Result.Content(
        backingPackageNames = dbItems.mapTo(mutableSetOf()) { it.packageName },
        items = filteredItems,
        remainingItems = if (start == 0) {
          filteredItems.subList(end, filteredItems.size)
        } else {
          filteredItems.filterIndexed { index, _ -> index !in start until end }
        },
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

  private fun isOnlySelfApp(items: Collection<AppListEntry>): Boolean {
    return items.size == 1 && items.first().packageName == ownPackageName
  }

  data class Request(
    val items: List<AppListEntry>,
    val keyword: String,
    val initialItemViewStateCount: Int = INITIAL_ITEM_VIEW_STATE_COUNT,
    val firstVisiblePosition: Int = 0
  )

  sealed interface Result {
    data object OnlySelf : Result

    data class Content(
      val backingPackageNames: Set<String>,
      val items: List<AppListEntry>,
      val remainingItems: List<AppListEntry>,
      val renderState: AppListRenderState,
      val packageStateSnapshot: AppListPackages
    ) : Result
  }

  private companion object {
    private const val INITIAL_ITEM_VIEW_STATE_COUNT = 32
  }
}
