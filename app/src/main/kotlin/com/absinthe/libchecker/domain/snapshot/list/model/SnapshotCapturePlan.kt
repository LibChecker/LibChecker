package com.absinthe.libchecker.domain.snapshot.list.model

import androidx.annotation.StringRes
import com.absinthe.libchecker.R

/** Only carried by the failed request; no settings or history are changed. */
internal data class SnapshotHistoryProtection(
  val limitExceeded: Boolean,
  val keepPrevious: Boolean,
  val increaseRetention: Boolean
) {
  init {
    require(keepPrevious || increaseRetention)
  }

  @get:StringRes
  val titleRes: Int
    get() = if (limitExceeded) R.string.snapshot_stats_limit else R.string.snapshot_stats_unreadable

  @get:StringRes
  val recoveryRes: Int
    get() = when {
      keepPrevious && increaseRetention -> R.string.snapshot_retry_keep_and_retention
      keepPrevious -> R.string.snapshot_retry_keep
      else -> R.string.snapshot_retry_retention
    }
}

sealed interface SnapshotCapturePlan {

  data class Capture(
    val dropPrevious: Boolean
  ) : SnapshotCapturePlan

  data class ConfirmKeepPrevious(
    val bridgeUri: String
  ) : SnapshotCapturePlan

  data object NoAction : SnapshotCapturePlan
}
