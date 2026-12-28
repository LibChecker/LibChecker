package com.absinthe.libchecker.domain.snapshot

import com.absinthe.libchecker.domain.app.detail.model.LibStringItem
import com.absinthe.libchecker.utils.dex.DexStats

/** Decoded values from the same package read that produced the serialized snapshot row. */
class SnapshotFields(
  val abi: Int,
  val libraries: List<LibStringItem>,
  val activities: List<String>,
  val services: List<String>,
  val receivers: List<String>,
  val providers: List<String>,
  val permissions: List<String>,
  val metadata: List<LibStringItem>,
  val stats: DexStats
)
