package com.absinthe.libchecker.domain.app.detail.action

import com.absinthe.libchecker.annotation.DEX
import com.absinthe.libchecker.annotation.METADATA
import com.absinthe.libchecker.annotation.SIGNATURES
import com.absinthe.libchecker.annotation.STATIC

internal class DetailTabActions private constructor(val click: Click, val hold: Hold) {
  enum class Click { NONE, DETAIL, SIGNATURE }
  enum class Hold { MENU, COPY_NAME, COPY_SOURCE }

  companion object {
    fun forTab(type: Int) = when (type) {
      DEX -> DetailTabActions(Click.NONE, Hold.COPY_NAME)
      STATIC -> DetailTabActions(Click.DETAIL, Hold.COPY_NAME)
      SIGNATURES -> DetailTabActions(Click.SIGNATURE, Hold.COPY_SOURCE)
      METADATA -> DetailTabActions(Click.NONE, Hold.MENU)
      else -> DetailTabActions(Click.DETAIL, Hold.MENU)
    }
  }
}
