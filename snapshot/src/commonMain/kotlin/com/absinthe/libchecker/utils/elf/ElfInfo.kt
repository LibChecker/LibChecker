package com.absinthe.libchecker.utils.elf

import com.absinthe.libchecker.annotation.ET_NOT_SET
import kotlinx.serialization.Serializable

@Serializable
data class ElfInfo(
  val elfType: Int = ET_NOT_SET,
  val pageSize: Int = -1,
  val zipAlignment: Long = -1
)
