package com.absinthe.libchecker.domain.app.detail.model

import com.absinthe.libchecker.utils.elf.ElfInfo
import kotlinx.serialization.Serializable

@Serializable
data class LibStringItem(
  val name: String,
  val size: Long = 0,
  val source: String? = null,
  val process: String? = null,
  val elfInfo: ElfInfo = ElfInfo()
)
