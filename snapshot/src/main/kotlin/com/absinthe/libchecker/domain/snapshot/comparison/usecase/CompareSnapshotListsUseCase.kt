package com.absinthe.libchecker.domain.snapshot.comparison.usecase

import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.domain.snapshot.model.SnapshotRecord
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class CompareSnapshotListsUseCase(
  private val compareSnapshotItems: CompareSnapshotItemsUseCase
) {

  suspend operator fun invoke(
    oldItems: List<SnapshotRecord>,
    newItems: List<SnapshotRecord>,
    trackPackageNames: Set<String>
  ): List<SnapshotDiffItem> {
    val oldMap = oldItems.associateBy { it.packageName }
    val newMap = newItems.associateBy { it.packageName }
    return compare(oldMap, newMap, trackPackageNames)
  }

  private suspend fun compare(
    oldMap: Map<String, SnapshotRecord>,
    newMap: Map<String, SnapshotRecord>,
    trackPackageNames: Set<String>
  ): List<SnapshotDiffItem> {
    val context = currentCoroutineContext()
    val diffList = mutableListOf<SnapshotDiffItem>()

    oldMap.forEach { (packageName, oldItem) ->
      context.ensureActive()
      if (packageName !in newMap) {
        compareSnapshotItems(oldItem, null, trackPackageNames)?.let(diffList::add)
      }
    }

    newMap.forEach { (packageName, newItem) ->
      context.ensureActive()
      if (packageName !in oldMap) {
        compareSnapshotItems(null, newItem, trackPackageNames)?.let(diffList::add)
      }
    }

    oldMap.forEach { (packageName, oldItem) ->
      context.ensureActive()
      val newItem = newMap[packageName] ?: return@forEach
      if (newItem.versionCode != oldItem.versionCode || newItem.lastUpdatedTime != oldItem.lastUpdatedTime) {
        compareSnapshotItems(oldItem, newItem, trackPackageNames)?.let(diffList::add)
      }
    }

    return diffList
  }
}
