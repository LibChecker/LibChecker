package com.absinthe.libchecker.domain.statistics.chart.usecase

import com.absinthe.libchecker.domain.app.list.model.AppListEntry
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

enum class PageSizeSupport { ALIGNED, NOT_ALIGNED, NO_NATIVE_LIBS }

fun interface PageSizeReader {
  // Missing metadata skips the item. It is not evidence of an incompatible library.
  suspend fun read(item: AppListEntry, checkCancellation: () -> Unit): PageSizeSupport?
}

fun interface PageSizeChartSource {
  fun openReader(): PageSizeReader
}

suspend fun PageSizeChartSource.alignmentGroups(
  items: List<AppListEntry>,
  showSystemApps: Boolean,
  onProgress: suspend (Int) -> Unit
): PageSize16KBChartData {
  val targets = items.chartTargets(showSystemApps)
  val supported = mutableListOf<AppListEntry>()
  val unsupported = mutableListOf<AppListEntry>()
  val noLibs = mutableListOf<AppListEntry>()
  val context = currentCoroutineContext()
  val reader = openReader()
  var progress = 0
  targets.forEachIndexed { index, item ->
    context.ensureActive()
    when (reader.read(item, context::ensureActive)) {
      PageSizeSupport.ALIGNED -> supported.add(item)
      PageSizeSupport.NOT_ALIGNED -> unsupported.add(item)
      PageSizeSupport.NO_NATIVE_LIBS -> noLibs.add(item)
      null -> Unit
    }
    val next = index * 100 / targets.size
    if (next > progress) {
      progress = next
      onProgress(next)
    }
  }
  return PageSize16KBChartData(supported, unsupported, noLibs)
}

data class PageSize16KBChartData(
  val support16KB: List<AppListEntry>,
  val notSupport16KB: List<AppListEntry>,
  val noNativeLibs: List<AppListEntry>
)
