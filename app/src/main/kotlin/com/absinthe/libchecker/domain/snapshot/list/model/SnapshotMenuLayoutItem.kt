package com.absinthe.libchecker.domain.snapshot.list.model

import com.absinthe.libchecker.domain.snapshot.display.SnapshotItemDisplayData

sealed interface SnapshotMenuLayoutItem {

  data class Demo(
    val displayData: SnapshotItemDisplayData
  ) : SnapshotMenuLayoutItem

  data object Options : SnapshotMenuLayoutItem
}

fun buildSnapshotMenuLayoutItems(demoDisplayData: SnapshotItemDisplayData): List<SnapshotMenuLayoutItem> = listOf(
  SnapshotMenuLayoutItem.Demo(demoDisplayData),
  SnapshotMenuLayoutItem.Options
)
