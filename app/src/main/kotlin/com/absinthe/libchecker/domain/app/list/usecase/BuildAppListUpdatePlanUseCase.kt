package com.absinthe.libchecker.domain.app.list.usecase

import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.list.TRACE_APP_LIST_BUILD_UPDATE_PLAN
import com.absinthe.libchecker.domain.app.list.stableAppListItemIdForKey
import com.absinthe.libchecker.domain.app.list.traceAppListSection

class BuildAppListUpdatePlanUseCase {

  operator fun invoke(request: Request): Plan {
    return traceAppListSection(TRACE_APP_LIST_BUILD_UPDATE_PLAN) {
      val removedPositions = request.currentItems.indices.filter {
        request.currentItems[it].packageName !in request.content.backingPackageNames
      }
      Plan(
        content = request.content,
        removedPositions = removedPositions,
        particleRemovalItemIds = removedPositions.map { stableAppListItemIdForKey(request.currentItems[it].packageName) },
        shouldReturnTopAfterRequestChange = request.syncChanged &&
          !request.highlightRefresh &&
          !request.hasUserScrolledList &&
          request.currentItems.isNotEmpty()
      )
    }
  }

  data class Request(
    val currentItems: List<LCItem>,
    val content: GetAppListContentUseCase.Result.Content,
    val syncChanged: Boolean,
    val highlightRefresh: Boolean,
    val hasUserScrolledList: Boolean
  )

  data class Plan(
    val content: GetAppListContentUseCase.Result.Content,
    val removedPositions: List<Int>,
    val particleRemovalItemIds: List<Long>,
    val shouldReturnTopAfterRequestChange: Boolean
  )
}
