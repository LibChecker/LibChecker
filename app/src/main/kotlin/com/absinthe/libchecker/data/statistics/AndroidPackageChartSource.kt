package com.absinthe.libchecker.data.statistics

import com.absinthe.libchecker.constant.Constants.MULTI_ARCH
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticNativeOperator
import com.absinthe.libchecker.domain.statistics.chart.usecase.AbiGroup
import com.absinthe.libchecker.domain.statistics.chart.usecase.PackageChartReader
import com.absinthe.libchecker.domain.statistics.chart.usecase.PackageChartSource
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer
import com.absinthe.libchecker.utils.extensions.getCompileSdkVersion
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import java.io.File
import timber.log.Timber

internal class AndroidPackageChartSource(private val packages: InstalledAppRepository) : PackageChartSource {
  override fun abiGroup(abi: Int): AbiGroup = when {
    NativeLibraryAnalyzer.hasNoNativeLibs(abi) -> AbiGroup.NO_LIBS
    abi % MULTI_ARCH in NativeLibraryAnalyzer.ABI_64_BIT -> AbiGroup.BIT_64
    abi % MULTI_ARCH in NativeLibraryAnalyzer.ABI_32_BIT -> AbiGroup.BIT_32
    else -> AbiGroup.NO_LIBS
  }

  override fun openReader(kind: StatisticNativeOperator): PackageChartReader {
    val inventory = runCatching { packages.getApplicationMap() }.getOrElseRecoverable { emptyMap() }
    return PackageChartReader { item, add ->
      runCatching {
        val info = inventory[item.packageName] ?: packages.getPackageInfo(item.packageName) ?: return@runCatching
        when (kind) {
          StatisticNativeOperator.TARGET_SDK -> info.applicationInfo?.targetSdkVersion?.let(add)

          StatisticNativeOperator.MIN_SDK -> info.applicationInfo?.minSdkVersion?.let(add)

          StatisticNativeOperator.COMPILE_SDK -> add(info.getCompileSdkVersion())

          StatisticNativeOperator.ABI -> {
            val source = info.applicationInfo?.sourceDir ?: return@runCatching
            NativeLibraryAnalyzer.getAbiSet(File(source), info, isApk = false, ignoreArch = true).forEach(add)
          }

          else -> error("Unsupported package grouping: $kind")
        }
      }.getOrElseRecoverable { Timber.e(it) }
    }
  }
}
