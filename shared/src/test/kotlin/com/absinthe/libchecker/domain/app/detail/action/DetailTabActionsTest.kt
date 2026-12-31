package com.absinthe.libchecker.domain.app.detail.action

import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.DEX
import com.absinthe.libchecker.annotation.METADATA
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.PERMISSION
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.annotation.SIGNATURES
import com.absinthe.libchecker.annotation.STATIC
import com.absinthe.libchecker.domain.app.detail.action.DetailTabActions.Click
import com.absinthe.libchecker.domain.app.detail.action.DetailTabActions.Hold
import kotlin.test.Test
import kotlin.test.assertEquals

class DetailTabActionsTest {
  @Test
  fun androidComponentsOpenDetailsAndMenus() {
    for (type in listOf(SERVICE, ACTIVITY, RECEIVER, PROVIDER)) {
      checkActions(type, Click.DETAIL, Hold.MENU)
    }
  }

  @Test
  fun signatureCopiesSourceWhileStaticAndDexCopyName() {
    checkActions(SIGNATURES, Click.SIGNATURE, Hold.COPY_SOURCE)
    checkActions(STATIC, Click.DETAIL, Hold.COPY_NAME)
    checkActions(DEX, Click.NONE, Hold.COPY_NAME)
  }

  @Test
  fun metadataLeavesClicksToPreviewButtonButKeepsMenu() {
    checkActions(METADATA, Click.NONE, Hold.MENU)
    checkActions(PERMISSION, Click.DETAIL, Hold.MENU)
    checkActions(NATIVE, Click.DETAIL, Hold.MENU)
  }

  private fun checkActions(type: Int, click: Click, hold: Hold) {
    val actions = DetailTabActions.forTab(type)
    assertEquals(click, actions.click, message = "click type=$type")
    assertEquals(hold, actions.hold, message = "hold type=$type")
  }
}
