package com.absinthe.libchecker.utils.elf

import android.os.Parcelable
import com.absinthe.libchecker.annotation.ET_NOT_SET
import kotlinx.parcelize.Parcelize
import kotlinx.serialization.Serializable

@Parcelize
@Serializable
data class ElfInfo(
  val elfType: Int = ET_NOT_SET,
  val pageSize: Int = -1,
  val zipAlignment: Long = -1
) : Parcelable
