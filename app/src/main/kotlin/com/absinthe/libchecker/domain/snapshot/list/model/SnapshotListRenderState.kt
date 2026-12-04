package com.absinthe.libchecker.domain.snapshot.list.model

import com.absinthe.libchecker.domain.snapshot.SnapshotListDisplayOptions
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.domain.snapshot.model.SnapshotPackageIconSource

data class SnapshotListRenderState(
  val displayOptions: SnapshotListDisplayOptions = SnapshotListDisplayOptions(),
  val packageIconSources: Map<String, SnapshotPackageIconSource> = emptyMap(),
  val apexPackageNames: Set<String> = emptySet(),
  val highlightText: String = ""
)

// Dashboard updates retain this identity and never resubmit the list.
internal class SnapshotListContent(
  val items: List<SnapshotDiffItem>,
  val renderState: SnapshotListRenderState,
  val hideUnchanged: Boolean
)
