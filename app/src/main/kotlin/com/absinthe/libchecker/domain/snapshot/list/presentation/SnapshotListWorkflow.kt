package com.absinthe.libchecker.domain.snapshot.list.presentation

import com.absinthe.libchecker.constant.options.withOption
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.domain.app.repository.AppListRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotSettingsRepository
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotDiffsUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotItemWithInstalledAppUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotItemsUseCase
import com.absinthe.libchecker.domain.snapshot.detail.model.SnapshotDetailDiffTextStyle
import com.absinthe.libchecker.domain.snapshot.detail.model.SnapshotDetailSection
import com.absinthe.libchecker.domain.snapshot.detail.usecase.SnapshotDetailSectionBuilder
import com.absinthe.libchecker.domain.snapshot.display.FormatSnapshotTimestampUseCase
import com.absinthe.libchecker.domain.snapshot.display.SnapshotDashboardCount
import com.absinthe.libchecker.domain.snapshot.display.SnapshotDashboardCounter
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotCapturePlan
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotSystemPropChange
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotTimeNodeListData
import com.absinthe.libchecker.domain.snapshot.list.usecase.BuildSnapshotCapturePlanUseCase
import com.absinthe.libchecker.domain.snapshot.list.usecase.BuildSnapshotListUpdatePlanUseCase
import com.absinthe.libchecker.domain.snapshot.list.usecase.BuildSnapshotSystemPropDisplayDataUseCase
import com.absinthe.libchecker.domain.snapshot.list.usecase.BuildSnapshotTimeNodeListDataUseCase
import com.absinthe.libchecker.domain.snapshot.list.usecase.DeleteSnapshotTimeStampUseCase
import com.absinthe.libchecker.domain.snapshot.list.usecase.GetSnapshotPackageIconSourcesUseCase
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.domain.snapshot.model.SnapshotPackageIconSource
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelection
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotContributionData
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.ComputeSnapshotContributionsUseCase
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.UpdateSnapshotAutoRemoveThresholdUseCase
import com.absinthe.libchecker.domain.snapshot.track.repository.SnapshotTrackChangeRepository
import com.absinthe.libraries.utils.manager.TimeRecorder
import timber.log.Timber

class SnapshotListWorkflow(
  repository: SnapshotRepository,
  private val compareSnapshotDiffs: CompareSnapshotDiffsUseCase,
  private val compareSnapshotItemWithInstalledApp: CompareSnapshotItemWithInstalledAppUseCase,
  private val snapshotDashboardCounter: SnapshotDashboardCounter,
  private val snapshotRepository: SnapshotRepository,
  private val buildSnapshotCapturePlanUseCase: BuildSnapshotCapturePlanUseCase,
  private val buildSnapshotListUpdatePlanUseCase: BuildSnapshotListUpdatePlanUseCase,
  private val buildSnapshotSystemPropDisplayDataUseCase: BuildSnapshotSystemPropDisplayDataUseCase,
  private val formatSnapshotTimestampUseCase: FormatSnapshotTimestampUseCase,
  private val snapshotSelection: SnapshotSelection,
  private val snapshotSettingsRepository: SnapshotSettingsRepository,
  private val snapshotTrackChangeRepository: SnapshotTrackChangeRepository
) {

  val targets = snapshotSelection.observeTarget(repository)

  private var snapshotDiffItems: List<SnapshotDiffItem> = emptyList()

  val selectedSnapshotTimestamp: Long
    get() = snapshotSelection.getCurrentTimestamp()

  suspend fun compareDiff(
    previousTimestamp: Long,
    currentTimestamp: Long?,
    shouldClearDiff: Boolean,
    onProgress: (Int) -> Unit
  ): List<SnapshotDiffItem>? {
    val timer = TimeRecorder().apply { start() }
    val diffItems = compareSnapshotDiffs(
      previousTimestamp = previousTimestamp,
      currentTimestamp = currentTimestamp,
      shouldClearDiff = shouldClearDiff,
      onProgress = onProgress
    )
    timer.end()
    Timber.d("compareDiff: $timer")
    return diffItems
  }

  fun buildSnapshotCapturePlan(): SnapshotCapturePlan {
    return buildSnapshotCapturePlanUseCase(selectedSnapshotTimestamp)
  }

  fun getSnapshotOptions(): Int {
    return snapshotSettingsRepository.options
  }

  fun getSnapshotOptionsDiff(previousOptions: Int): Int {
    return previousOptions.xor(snapshotSettingsRepository.options)
  }

  fun setSnapshotOption(option: Int, enabled: Boolean): Int {
    val newOptions = snapshotSettingsRepository.options.withOption(option, enabled)
    snapshotSettingsRepository.options = newOptions
    return newOptions
  }

  suspend fun compareItemDiff(
    timeStamp: Long = selectedSnapshotTimestamp,
    packageName: String
  ): SnapshotDiffItem? {
    return compareSnapshotItemWithInstalledApp(timeStamp, packageName)
  }

  suspend fun getTimeStamps(): List<TimeStampItem> {
    return snapshotRepository.getTimeStamps()
  }

  // Mutations replace the list, so a background filter can safely keep this snapshot.
  internal suspend fun buildRows(query: String) = buildSnapshotListUpdatePlanUseCase(snapshotDiffItems, query)

  suspend fun getSystemPropDisplayData(timestamp: Long): List<SnapshotSystemPropChange> {
    return buildSnapshotSystemPropDisplayDataUseCase(timestamp)
  }

  fun clearSnapshotDiffItems() {
    snapshotDiffItems = emptyList()
  }

  fun applyDiffItems(items: List<SnapshotDiffItem>) {
    snapshotDiffItems = items
  }

  fun getFormatDateString(timestamp: Long): String {
    return formatSnapshotTimestampUseCase(timestamp)
  }

  fun consumeTrackItemsChanged(): Boolean {
    return snapshotTrackChangeRepository.consumeChanged()
  }

  fun restoreSelection(expected: Long, previous: Long) = snapshotSelection.replaceIfSelected(expected, previous)

  fun setSelectedSnapshotTimestamp(timestamp: Long) {
    snapshotSelection.setCurrentTimestamp(timestamp)
  }

  suspend fun getDashboardCount(timestamp: Long): SnapshotDashboardCount {
    Timber.d("getDashboardCount: $timestamp")
    return snapshotDashboardCounter(timestamp)
  }

  fun applyDiffItemChange(
    item: SnapshotDiffItem
  ): List<SnapshotDiffItem> {
    snapshotDiffItems = snapshotDiffItems.filterNot { it.packageName == item.packageName } + item
    return snapshotDiffItems
  }

  fun applyDiffItemRemove(
    packageName: String
  ): List<SnapshotDiffItem> {
    snapshotDiffItems = snapshotDiffItems.filterNot { it.packageName == packageName }
    return snapshotDiffItems
  }
}
