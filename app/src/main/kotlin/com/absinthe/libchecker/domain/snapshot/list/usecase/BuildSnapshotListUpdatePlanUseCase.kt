package com.absinthe.libchecker.domain.snapshot.list.usecase

import com.absinthe.libchecker.constant.options.SnapshotOptions
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotSettingsRepository
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotListContent
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotListRenderState
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class BuildSnapshotListUpdatePlanUseCase(
  private val getSnapshotPackageIconSources: GetSnapshotPackageIconSourcesUseCase,
  private val installedAppRepository: InstalledAppRepository,
  private val snapshotSettingsRepository: SnapshotSettingsRepository
) {

  internal suspend operator fun invoke(sourceItems: List<SnapshotDiffItem>, query: String): SnapshotListContent {
    val hideNoComponentChanges =
      snapshotSettingsRepository.options.and(SnapshotOptions.HIDE_NO_COMPONENT_CHANGES) != 0
    val displayOptions = snapshotSettingsRepository.listDisplayOptions
    val sortedItems = withContext(Dispatchers.Default) {
      SnapshotListContent.selectItems(sourceItems, query, hideNoComponentChanges)
    }
    return SnapshotListContent(
      sortedItems,
      SnapshotListRenderState(
        displayOptions = displayOptions,
        highlightText = query,
        packageIconSources = getSnapshotPackageIconSources(sortedItems.map(SnapshotDiffItem::packageName)),
        apexPackageNames = withContext(Dispatchers.IO) { installedAppRepository.getApexPackageNames() }
      ),
      hideNoComponentChanges
    )
  }
}

fun stableSnapshotDiffItemIdFor(item: SnapshotDiffItem): Long {
  val state = when {
    item.deleted -> "deleted"
    item.newInstalled -> "new"
    else -> "normal"
  }
  return "${item.packageName}:$state".hashCode().toLong()
}
