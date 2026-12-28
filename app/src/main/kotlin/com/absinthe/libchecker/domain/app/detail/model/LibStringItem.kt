package com.absinthe.libchecker.domain.app.detail.model

import android.os.Parcelable
import com.absinthe.libchecker.utils.elf.ElfInfo
import kotlinx.parcelize.Parcelize
import kotlinx.serialization.Serializable

const val DISABLED = "DISABLED"
const val EXPORTED = "EXPORTED"

@Parcelize
@Serializable
data class LibStringItem(
  val name: String,
  val size: Long = 0,
  val source: String? = null,
  val process: String? = null,
  val elfInfo: ElfInfo = ElfInfo()
) : Parcelable

internal fun Int.isOptionEnabled(option: Int): Boolean {
  return (this and option) > 0
}
