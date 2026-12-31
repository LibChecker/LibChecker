package com.absinthe.libchecker.domain.app.list.model

data class AppListItemMetadataDisplay(
  val versionInfo: String,
  val abiInfo: CharSequence,
  val useDetachedAbiBadges: Boolean,
  val badgeAbi: Int?,
  val isAbiBadge64Bit: Boolean,
  val showMultiArchBadge: Boolean,
  val tintAbiLabels: Boolean,
  val showFrozenBadge: Boolean
) {

  companion object {
    fun create(viewState: AppListItemViewState): AppListItemMetadataDisplay {
      return AppListItemMetadataDisplay(
        versionInfo = viewState.versionInfo,
        abiInfo = viewState.abiInfo,
        useDetachedAbiBadges = viewState.useDetachedAbiBadges,
        badgeAbi = viewState.badgeAbi,
        isAbiBadge64Bit = viewState.isAbiBadge64Bit,
        showMultiArchBadge = viewState.showMultiArchBadge,
        tintAbiLabels = viewState.tintAbiLabels,
        showFrozenBadge = viewState.showFrozenBadge
      )
    }
  }
}
