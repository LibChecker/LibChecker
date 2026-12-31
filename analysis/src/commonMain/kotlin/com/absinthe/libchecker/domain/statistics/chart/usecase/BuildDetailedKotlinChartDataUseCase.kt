package com.absinthe.libchecker.domain.statistics.chart.usecase

import com.absinthe.libchecker.domain.app.feature.Features
import com.absinthe.libchecker.domain.app.feature.featureEvidence
import com.absinthe.libchecker.domain.app.list.model.AppListEntry
import com.absinthe.libchecker.domain.statistics.chart.repository.KotlinVersionRepository
import com.absinthe.libchecker.utils.processInOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class BuildDetailedKotlinChartDataUseCase(
  private val kotlinVersionRepository: KotlinVersionRepository
) {
  suspend operator fun invoke(
    items: List<AppListEntry>,
    showSystemApps: Boolean,
    onProgress: suspend (Int) -> Unit
  ): List<KotlinVersionChartGroup> = withContext(Dispatchers.IO) {
    val targets = items.chartTargets(showSystemApps)
    val versions = arrayOfNulls<String>(targets.size)
    val scans = mutableListOf<Int>()
    targets.forEachIndexed { index, item ->
      ensureActive()
      when (item.features.featureEvidence(Features.KOTLIN_USED)) {
        true -> scans.add(index)
        false -> versions[index] = UNUSED
        null -> Unit
      }
    }
    var completed = targets.size - scans.size
    var lastProgress = -1
    suspend fun reportProgress() {
      val progress = completed * 100 / targets.size
      if (progress != lastProgress) {
        lastProgress = progress
        onProgress(progress)
      }
    }
    if (completed > 0) reportProgress()
    processInOrder(scans, 2, { _, index ->
      index to kotlinVersionRepository.getVersion(targets[index].packageName)
    }) { (index, version) ->
      versions[index] = version
      completed++
      reportProgress()
    }
    val groups = linkedMapOf<String?, MutableList<AppListEntry>>()
    targets.forEachIndexed { index, item ->
      groups.getOrPut(versions[index]) { mutableListOf() }.add(item)
    }
    groups.entries.sortedWith { a, b ->
      compareValuesBy(a.key, b.key, { it == UNUSED }, { it == null }).takeIf { it != 0 }
        ?: compareVersions(a.key.orEmpty(), b.key.orEmpty())
    }.map { (version, apps) -> KotlinVersionChartGroup(version, apps) }
  }

  private fun compareVersions(left: String, right: String): Int {
    val a = left.split('.', '-')
    val b = right.split('.', '-')
    for (index in 0 until maxOf(a.size, b.size)) {
      val x = a.getOrNull(index).orEmpty()
      val y = b.getOrNull(index).orEmpty()
      val xInt = x.toIntOrNull()
      val yInt = y.toIntOrNull()
      val comparison = if (xInt != null && yInt != null) {
        xInt.compareTo(yInt)
      } else {
        x.compareTo(y)
      }
      if (comparison != 0) return comparison
    }
    return 0
  }

  companion object {
    const val UNUSED = ""
  }
}

data class KotlinVersionChartGroup(val version: String?, val items: List<AppListEntry>)
