package com.absinthe.libchecker.domain.app.list

import android.content.Context
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.app.list.model.AppListEntry
import com.absinthe.libchecker.domain.app.list.model.AppListItemIconDisplay
import com.absinthe.libchecker.domain.app.list.model.AppListItemViewState
import com.absinthe.libchecker.domain.app.model.PackageInfoFormatter
import com.absinthe.libchecker.domain.app.packageinfo.InstalledPackageState
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer

internal object AndroidAppListRows {
  fun create(
    context: Context,
    item: AppListEntry,
    packageState: InstalledPackageState,
    icon: AppListItemIconDisplay?,
    options: Int,
    isApexPackage: Boolean = false,
    pending: Boolean = false
  ): AppListItemViewState {
    val abi = item.abi.toInt()
    val baseAbi = abi % Constants.MULTI_ARCH
    val buildVersionsInfo = PackageInfoFormatter.getBuildVersionsInfo(
      packageInfo = packageState.packageInfo,
      packageName = item.packageName,
      options = options,
      isApexPackage = isApexPackage
    )
    val example = item.packageName == Constants.EXAMPLE_PACKAGE
    return AppListItemViewState.create(
      item = item,
      options = options,
      icon = icon,
      abiInfo = PackageInfoFormatter.getAbiString(context, abi, false) + buildVersionsInfo,
      accessibilityAbiInfo = PackageInfoFormatter.getAbiString(context, abi, true) + buildVersionsInfo,
      is64Bit = NativeLibraryAnalyzer.isAbi64Bit(baseAbi),
      missing = !pending && !example && packageState.packageInfo == null,
      frozen = !pending && !example && packageState.isFrozen
    )
  }

  fun createPending(context: Context, item: AppListEntry, options: Int) = create(context, item, InstalledPackageState(null, false), null, options, pending = true)
}
