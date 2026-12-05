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
import com.absinthe.libchecker.constant.AbilityType
import com.absinthe.libchecker.domain.app.detail.action.DetailTabActions.Click
import com.absinthe.libchecker.domain.app.detail.action.DetailTabActions.Hold
import org.junit.Assert.assertEquals
import org.junit.Test

class DetailTabActionsTest {
  @Test
  fun overlappingAbilityIdsNeverOpenAndroidComponentActions() {
    for (type in listOf(AbilityType.PAGE, AbilityType.SERVICE, AbilityType.WEB, AbilityType.DATA)) {
      checkActions(type, Click.NONE, Hold.COPY_NAME, ability = true)
    }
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

  private fun checkActions(type: Int, click: Click, hold: Hold, ability: Boolean = false) {
    val actions = DetailTabActions.forTab(type, ability)
    assertEquals("click type=$type ability=$ability", click, actions.click)
    assertEquals("hold type=$type ability=$ability", hold, actions.hold)
  }
}
