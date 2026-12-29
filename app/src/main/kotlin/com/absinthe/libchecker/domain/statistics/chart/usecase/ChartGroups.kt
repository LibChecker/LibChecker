package com.absinthe.libchecker.domain.statistics.chart.usecase

import com.absinthe.libchecker.constant.Constants.MULTI_ARCH
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.feature.featureEvidence
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticNativeOperator
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer
import com.absinthe.libchecker.utils.extensions.getCompileSdkVersion
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import java.io.File
import java.util.TreeMap
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import timber.log.Timber

internal fun List<LCItem>.chartTargets(showSystemApps: Boolean) = if (showSystemApps) this else filterNot { it.isSystem }

internal data class MatchGroups(
  val matched: List<LCItem>,
  val unmatched: List<LCItem>,
  val unknown: List<LCItem>,
  val matchedFacetIds: Map<String, List<String>> = emptyMap()
)

internal suspend fun featureGroups(items: List<LCItem>, flag: Int, showSystemApps: Boolean): MatchGroups {
  val yes = mutableListOf<LCItem>()
  val no = mutableListOf<LCItem>()
  val unknown = mutableListOf<LCItem>()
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

internal suspend fun abiGroups(items: List<LCItem>, showSystemApps: Boolean): List<List<LCItem>> {
  val groups = List(3) { mutableListOf<LCItem>() }
  val context = currentCoroutineContext()
  for (item in items.chartTargets(showSystemApps)) {
    context.ensureActive()
    val abi = item.abi.toInt()
    val index = when {
      NativeLibraryAnalyzer.hasNoNativeLibs(abi) -> 2
      abi % MULTI_ARCH in NativeLibraryAnalyzer.ABI_64_BIT -> 0
      abi % MULTI_ARCH in NativeLibraryAnalyzer.ABI_32_BIT -> 1
      else -> 2
    }
    groups[index].add(item)
  }
  return groups
}

// Numeric keys define the bar order. A detailed ABI scan may put an app in several bars.
internal class PackageChartGroups(private val packages: InstalledAppRepository) {
  suspend operator fun invoke(
    items: List<LCItem>,
    kind: StatisticNativeOperator,
    showSystemApps: Boolean,
    onProgress: suspend (Int) -> Unit = {}
  ): Map<Int, List<LCItem>> {
    val targets = items.chartTargets(showSystemApps)
    val result = TreeMap<Int, MutableList<LCItem>>()
    val context = currentCoroutineContext()
    val inventory = runCatching { packages.getApplicationMap() }.getOrElseRecoverable { emptyMap() }
    var progress = 0
    targets.forEachIndexed { index, item ->
      context.ensureActive()
      runCatching {
        val info = inventory[item.packageName] ?: packages.getPackageInfo(item.packageName) ?: return@runCatching
        fun add(key: Int) {
          result.getOrPut(key) { mutableListOf() }.add(item)
        }
        when (kind) {
          StatisticNativeOperator.TARGET_SDK -> info.applicationInfo?.targetSdkVersion?.let(::add)

          StatisticNativeOperator.MIN_SDK -> info.applicationInfo?.minSdkVersion?.let(::add)

          StatisticNativeOperator.COMPILE_SDK -> add(info.getCompileSdkVersion())

          StatisticNativeOperator.ABI -> {
            val source = info.applicationInfo?.sourceDir ?: return@runCatching
            NativeLibraryAnalyzer.getAbiSet(File(source), info, isApk = false, ignoreArch = true).forEach(::add)
          }

          else -> error("Unsupported package grouping: $kind")
        }
      }.getOrElseRecoverable { Timber.e(it) }
      if (kind == StatisticNativeOperator.ABI) {
        val next = index * 100 / targets.size
        if (next > progress) {
          progress = next
          onProgress(next)
        }
      }
    }
    return result
  }
}
