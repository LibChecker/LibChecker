package com.absinthe.libchecker.domain.snapshot.model

import com.absinthe.libchecker.annotation.LibType

data class SnapshotDetailItem(
  val name: String,
  val title: String,
  val extra: CharSequence,
  val diffType: Int,
  @LibType val itemType: Int,
  val previousName: String? = null
)
