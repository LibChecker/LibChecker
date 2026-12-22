package com.absinthe.libchecker.domain.app.detail.presentation

import android.os.Parcelable
import com.absinthe.libchecker.annotation.PERMISSION
import com.absinthe.libchecker.annotation.isComponentType
import kotlinx.parcelize.Parcelize

@Parcelize
data class DetailFilterState(
  val sortMode: Int,
  val processMode: Boolean,
  val query: String = "",
  val process: String? = null,
  val onlyNotGranted: Boolean = false
) : Parcelable {
  val recognizedFirst: Boolean get() = sortMode != MODE_SORT_BY_LIB

  fun forTab(type: Int): DetailFilterState {
    val showProcesses = processMode && isComponentType(type)
    return copy(
      processMode = showProcesses,
      process = process.takeIf { showProcesses },
      onlyNotGranted = type == PERMISSION && onlyNotGranted
    )
  }
}
