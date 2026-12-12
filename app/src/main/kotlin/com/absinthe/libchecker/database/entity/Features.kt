package com.absinthe.libchecker.database.entity

object Features {
  const val SPLIT_APKS = 1 shl 0
  const val KOTLIN_USED = 1 shl 1
  const val AGP = 1 shl 2
  const val XPOSED_MODULE = 1 shl 3
  const val PLAY_SIGNING = 1 shl 4
  const val PWA = 1 shl 5
  const val JETPACK_COMPOSE = 1 shl 6
  const val COMPOSE_MULTIPLATFORM_RESOURCES = 1 shl 10
  const val LIVE_UPDATE_NOTIFICATION = 1 shl 11

  object Ext {
    const val APPLICATION_PROP = -1 shl 0
    const val APPLICATION_INSTALL_SOURCE = -1 shl 1
    const val ELF_PAGE_SIZE_16KB = -1 shl 2
    const val ELF_PAGE_SIZE_16KB_COMPAT = -1 shl 3
    const val APPLICATION_ICONS = -1 shl 4
    const val APP_FUNCTION = -1 shl 5
    const val BUNDLED_FONTS = -1 shl 6
  }
}

// Reserved persistence bit. Rotate it when evidence rules change so old rows are
// refreshed in normal batches, including after restoring an older database.
// Bits 29 and 30 predate the shared AGP fallback policy.
internal const val CURRENT_FEATURE_SCAN = 1 shl 28

enum class FeatureScanStatus { COMPLETE, RETRY, BUDGET_EXHAUSTED }

data class FeatureUpdate(
  val packageName: String,
  val installedTime: Long,
  val lastUpdatedTime: Long,
  val flags: Int,
  val status: FeatureScanStatus
) {
  val complete get() = status == FeatureScanStatus.COMPLETE
  val needsRetry get() = status == FeatureScanStatus.RETRY
  val storedFlags get() = if (!needsRetry) flags or CURRENT_FEATURE_SCAN else flags
}
