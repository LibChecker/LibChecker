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
) {
  companion object {
    fun selectItems(sourceItems: List<SnapshotDiffItem>, query: String, hideNoComponentChanges: Boolean): List<SnapshotDiffItem> = sourceItems.asSequence()
      .filter { it.matchesSearchKeyword(query) }
      .filterNot { hideNoComponentChanges && it.isNothingChanged() }
      .sortedByDescending { it.updateTime }
      .toList()

    private fun SnapshotDiffItem.matchesSearchKeyword(keyword: String): Boolean {
      if (keyword.isEmpty()) {
        return true
      }
      return packageName.contains(keyword, ignoreCase = true) ||
        labelDiff.old.contains(keyword, ignoreCase = true) ||
        labelDiff.new?.contains(keyword, ignoreCase = true) == true
    }
  }
}
