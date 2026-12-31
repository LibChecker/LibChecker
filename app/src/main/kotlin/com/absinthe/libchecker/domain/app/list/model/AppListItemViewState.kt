package com.absinthe.libchecker.domain.app.list.model

import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.constant.options.AdvancedOptions

data class AppListItemViewState(
  val icon: AppListItemIconDisplay?,
  val isPackageMissing: Boolean,
  val versionInfo: String,
  val abiInfo: CharSequence,
  val accessibilityAbiInfo: CharSequence,
  val useDetachedAbiBadges: Boolean,
  val badgeAbi: Int?,
  val isAbiBadge64Bit: Boolean,
  val showMultiArchBadge: Boolean,
  val tintAbiLabels: Boolean,
  val showFrozenBadge: Boolean
) {

  internal fun hasSameDisplay(other: AppListItemViewState): Boolean {
    if (icon?.cacheKey != other.icon?.cacheKey) return false
    // Platform sources can differ for the same rendered icon.
    return if (icon == other.icon) this == other else copy(icon = other.icon) == other
  }

  companion object {
    private const val BUILD_LABELS = AdvancedOptions.SHOW_ANDROID_VERSION or AdvancedOptions.SHOW_TARGET_API or
      AdvancedOptions.SHOW_MIN_API or AdvancedOptions.SHOW_COMPILE_API

    internal fun create(
      item: AppListEntry,
      options: Int,
      icon: AppListItemIconDisplay?,
      abiInfo: String,
      accessibilityAbiInfo: String,
      is64Bit: Boolean,
      missing: Boolean,
      frozen: Boolean
    ): AppListItemViewState {
      val abi = item.abi.toInt()
      return AppListItemViewState(
        icon = icon,
        isPackageMissing = missing,
        versionInfo = "${item.versionName} (${item.versionCode})",
        abiInfo = abiInfo,
        accessibilityAbiInfo = accessibilityAbiInfo,
        useDetachedAbiBadges = options and BUILD_LABELS == BUILD_LABELS,
        badgeAbi = abi.takeUnless { it == Constants.OVERLAY || it == Constants.ERROR },
        isAbiBadge64Bit = is64Bit,
        showMultiArchBadge = abi / Constants.MULTI_ARCH == 1,
        tintAbiLabels = options and AdvancedOptions.TINT_ABI_LABEL != 0,
        showFrozenBadge = frozen
      )
    }
  }
}
