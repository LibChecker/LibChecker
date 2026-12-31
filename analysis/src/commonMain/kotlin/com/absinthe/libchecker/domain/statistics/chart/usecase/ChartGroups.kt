package com.absinthe.libchecker.domain.statistics.chart.usecase

import com.absinthe.libchecker.domain.app.feature.featureEvidence
import com.absinthe.libchecker.domain.app.list.model.AppListEntry
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticNativeOperator
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

fun List<AppListEntry>.chartTargets(showSystemApps: Boolean) = if (showSystemApps) this else filterNot { it.isSystem }

data class MatchGroups(
  val matched: List<AppListEntry>,
  val unmatched: List<AppListEntry>,
  val unknown: List<AppListEntry>,
  val matchedFacetIds: Map<String, List<String>> = emptyMap()
)

suspend fun featureGroups(items: List<AppListEntry>, flag: Int, showSystemApps: Boolean): MatchGroups {
  val yes = mutableListOf<AppListEntry>()
  val no = mutableListOf<AppListEntry>()
  val unknown = mutableListOf<AppListEntry>()
  val context = currentCoroutineContext()
  for (item in items.chartTargets(showSystemApps)) {
    context.ensureActive()
    when (item.features.featureEvidence(flag)) {
      true -> yes.add(item)
      false -> no.add(item)
      null -> unknown.add(item)
    }
  }
  return MatchGroups(yes, no, unknown)
}

enum class AbiGroup { BIT_64, BIT_32, NO_LIBS }

fun interface PackageChartReader {
  fun read(item: AppListEntry, add: (Int) -> Unit)
}

interface PackageChartSource {
  fun abiGroup(abi: Int): AbiGroup

  fun openReader(kind: StatisticNativeOperator): PackageChartReader
}

suspend fun PackageChartSource.abiGroups(items: List<AppListEntry>, showSystemApps: Boolean): Map<AbiGroup, List<AppListEntry>> {
  val groups = AbiGroup.entries.associateWith { mutableListOf<AppListEntry>() }
  val context = currentCoroutineContext()
  for (item in items.chartTargets(showSystemApps)) {
    context.ensureActive()
    groups.getValue(abiGroup(item.abi.toInt())).add(item)
  }
  return groups
}

// Numeric keys define the bar order. A detailed ABI scan may put an app in several bars.
suspend fun PackageChartSource.groups(
  items: List<AppListEntry>,
  kind: StatisticNativeOperator,
  showSystemApps: Boolean,
  onProgress: suspend (Int) -> Unit = {}
): Map<Int, List<AppListEntry>> {
  val targets = items.chartTargets(showSystemApps)
  val result = mutableMapOf<Int, MutableList<AppListEntry>>()
  val context = currentCoroutineContext()
  val reader = openReader(kind)
  var progress = 0
  targets.forEachIndexed { index, item ->
    context.ensureActive()
    reader.read(item) { key -> result.getOrPut(key) { mutableListOf() }.add(item) }
    if (kind == StatisticNativeOperator.ABI) {
      val next = index * 100 / targets.size
      if (next > progress) {
        progress = next
        onProgress(next)
      }
    }
  }
  return result.keys.sorted().associateWith(result::getValue)
}
