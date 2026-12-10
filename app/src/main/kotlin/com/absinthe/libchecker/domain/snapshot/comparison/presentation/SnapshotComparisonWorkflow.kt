package com.absinthe.libchecker.domain.snapshot.comparison.presentation

import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.comparison.archive.ArchiveSnapshotItem
import com.absinthe.libchecker.domain.snapshot.comparison.archive.BuildArchiveSnapshotItemUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonInput
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonInputs
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonLists
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonPlan
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.snapshotPairDiff
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDiffCache
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class SnapshotComparisonWorkflow(
  private val repository: SnapshotRepository,
  private val buildArchiveSnapshotItem: BuildArchiveSnapshotItemUseCase,
  private val resolveCacheDir: () -> File
) {
  suspend fun prepareArchives(
    inputs: SnapshotComparisonInputs,
    iconSize: Int
  ): ArchivePreparation {
    val cacheDir = resolveCacheDir()
    var hasNotEnoughStorageSpace = false
    suspend fun read(input: SnapshotComparisonInput): ArchiveSnapshotItem? {
      val uri = input.uri ?: return null
      return runCatching {
        buildArchiveSnapshotItem(uri, cacheDir, iconSize) { hasNotEnoughStorageSpace = true }
      }.getOrElseRecoverable { null }
    }
    val left = read(inputs.left)
    val right = read(inputs.right)
    return ArchivePreparation(left, right, hasNotEnoughStorageSpace)
  }

  suspend fun buildPlan(
    inputs: SnapshotComparisonInputs,
    leftArchive: ArchiveSnapshotItem?,
    rightArchive: ArchiveSnapshotItem?
  ): SnapshotComparisonPlan? {
    val leftTimestamp = inputs.left.timestamp
    val rightTimestamp = inputs.right.timestamp
    return when {
      leftTimestamp > 0 && rightTimestamp > 0 -> {
        if (leftTimestamp == rightTimestamp) {
          null
        } else {
          SnapshotComparisonPlan.TimestampRange(
            previousTimestamp = leftTimestamp.coerceAtMost(rightTimestamp),
            currentTimestamp = leftTimestamp.coerceAtLeast(rightTimestamp)
          )
        }
      }

      leftArchive != null && rightArchive != null -> {
        SnapshotComparisonPlan.ArchivePair(
          left = leftArchive,
          right = rightArchive,
          requiresDifferentPackageConfirmation =
          leftArchive.snapshotItem.packageName != rightArchive.snapshotItem.packageName
        )
      }

      else -> buildComparisonLists(
        leftTimestamp = leftTimestamp,
        leftPackage = leftArchive?.snapshotItem,
        rightTimestamp = rightTimestamp,
        rightPackage = rightArchive?.snapshotItem
      )?.let(SnapshotComparisonPlan::SnapshotLists)
    }
  }

  fun buildPairDiff(left: SnapshotItem, right: SnapshotItem): SnapshotDiffItem {
    return snapshotPairDiff(left, right, packageName = "${left.packageName}/${right.packageName}", updateTime = -1)
  }

  private suspend fun buildComparisonLists(
    leftTimestamp: Long,
    leftPackage: SnapshotItem?,
    rightTimestamp: Long,
    rightPackage: SnapshotItem?
  ): SnapshotComparisonLists? = withContext(Dispatchers.IO) {
    val leftSnapshots = when {
      leftPackage != null -> listOf(leftPackage)
      leftTimestamp > 0 -> getSnapshots(leftTimestamp, rightPackage?.packageName)
      else -> return@withContext null
    }
    val rightSnapshots = when {
      rightPackage != null -> listOf(rightPackage)
      rightTimestamp > 0 -> getSnapshots(rightTimestamp, leftPackage?.packageName)
      else -> return@withContext null
    }
    SnapshotComparisonLists(leftSnapshots, rightSnapshots)
  }

  private suspend fun getSnapshots(timestamp: Long, packageName: String?): List<SnapshotItem> {
    return SnapshotDiffCache.exclusive {
      packageName?.let {
        repository.getSnapshot(timestamp, it)?.let(::listOf).orEmpty()
      } ?: repository.getSnapshots(timestamp)
    }
  }

  data class ArchivePreparation(
    val leftArchive: ArchiveSnapshotItem?,
    val rightArchive: ArchiveSnapshotItem?,
    val hasNotEnoughStorageSpace: Boolean
  )
}
