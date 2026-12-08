package com.absinthe.libchecker.domain.app.list.model

import android.content.Context
import androidx.annotation.DrawableRes
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.constant.options.AdvancedOptions
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.model.PackageInfoFormatter
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer

data class AppListItemViewState(
  val icon: AppListItemIconDisplay?,
  val isPackageMissing: Boolean,
  val versionInfo: String,
  val abiInfo: CharSequence,
  val accessibilityAbiInfo: CharSequence,
  val useDetachedAbiBadges: Boolean,
  @DrawableRes val abiBadgeRes: Int,
  @DrawableRes val largeAbiBadgeRes: Int,
  val isAbiBadge64Bit: Boolean,
  val showMultiArchBadge: Boolean,
  val tintAbiLabels: Boolean,
  val packageBadge: PackageBadge?
) {

  internal fun hasSameDisplay(other: AppListItemViewState): Boolean {
    if (icon?.key != other.icon?.key) return false
    // PackageInfo instances can differ for the same rendered icon.
    return if (icon == other.icon) this == other else copy(icon = other.icon) == other
  }

  enum class PackageBadge {
    Harmony,
    Frozen
  }

  companion object {
    fun create(
      context: Context,
      item: LCItem,
      packageState: InstalledPackageState,
      options: Int,
      isApexPackage: Boolean = false
    ): AppListItemViewState {
      val abi = item.abi.toInt()
      val baseAbi = abi % Constants.MULTI_ARCH
      val buildVersionsInfo = PackageInfoFormatter.getBuildVersionsInfo(
        packageInfo = packageState.packageInfo,
        packageName = item.packageName,
        options = options,
        isApexPackage = isApexPackage
      )
      val abiInfo = StringBuilder()
        .append(PackageInfoFormatter.getAbiString(context, abi, false))
        .append(buildVersionsInfo)
      val accessibilityAbiInfo = StringBuilder()
        .append(PackageInfoFormatter.getAbiString(context, abi, true))
        .append(buildVersionsInfo)

      return AppListItemViewState(
        icon = AppListItemIconDisplay.create(context, item.packageName, packageState.packageInfo),
        isPackageMissing = packageState.packageInfo == null && item.packageName != Constants.EXAMPLE_PACKAGE,
        versionInfo = "${item.versionName} (${item.versionCode})",
        abiInfo = abiInfo.toString(),
        accessibilityAbiInfo = accessibilityAbiInfo.toString(),
        useDetachedAbiBadges = shouldUseDetachedAbiBadges(options),
        abiBadgeRes = getAbiBadgeResource(abi),
        largeAbiBadgeRes = getLargeAbiBadgeResource(abi),
        isAbiBadge64Bit = NativeLibraryAnalyzer.isAbi64Bit(baseAbi),
        showMultiArchBadge = abi / Constants.MULTI_ARCH == 1,
        tintAbiLabels = (options and AdvancedOptions.TINT_ABI_LABEL) > 0,
        packageBadge = when {
          item.packageName == Constants.EXAMPLE_PACKAGE -> null
          item.variant == Constants.VARIANT_HAP -> PackageBadge.Harmony
          packageState.isFrozen -> PackageBadge.Frozen
          else -> null
        }
      )
    }

    fun createPending(
      context: Context,
      item: LCItem,
      options: Int
    ): AppListItemViewState {
      return create(
        context = context,
        item = item,
        packageState = InstalledPackageState(
          packageInfo = null,
          isFrozen = false
        ),
        options = options
      ).copy(
        isPackageMissing = false,
        packageBadge = null
      )
    }

    private fun shouldUseDetachedAbiBadges(options: Int): Boolean {
      return listOf(
        AdvancedOptions.SHOW_ANDROID_VERSION,
        AdvancedOptions.SHOW_TARGET_API,
        AdvancedOptions.SHOW_MIN_API,
        AdvancedOptions.SHOW_COMPILE_API
      ).count { (options and it) > 0 } >= 4
    }

    private fun getAbiBadgeResource(abi: Int): Int {
      return if (abi == Constants.OVERLAY || abi == Constants.ERROR) {
        0
      } else {
        PackageInfoFormatter.getAbiBadgeResource(abi)
      }
    }

    private fun getLargeAbiBadgeResource(abi: Int): Int {
      return if (abi == Constants.OVERLAY || abi == Constants.ERROR) {
        0
      } else {
        PackageInfoFormatter.getLargeAbiBadgeResource(abi)
      }
    }
  }
}
