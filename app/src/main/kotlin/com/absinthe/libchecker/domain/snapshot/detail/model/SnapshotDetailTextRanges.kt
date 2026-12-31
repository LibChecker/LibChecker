package com.absinthe.libchecker.domain.snapshot.detail.model

internal fun snapshotDetailDiffArrowIndices(text: CharSequence): List<Int> {
  return text.indices.filter { text[it] == SNAPSHOT_DETAIL_DIFF_ARROW[0] }
}

internal fun snapshotDetailMetricDeltaRanges(text: CharSequence): List<IntRange> {
  val result = mutableListOf<IntRange>()
  var lineStart = 0
  while (lineStart < text.length) {
    val lineEnd = text.indexOf('\n', lineStart).takeIf { it >= 0 } ?: text.length
    if (text[lineStart] == '+' || text[lineStart] == '-') {
      result += lineStart until lineEnd
    }
    lineStart = lineEnd + 1
  }
  return result
}

internal const val SNAPSHOT_DETAIL_DIFF_ARROW = "→"
