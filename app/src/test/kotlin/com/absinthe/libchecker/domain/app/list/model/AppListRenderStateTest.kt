package com.absinthe.libchecker.domain.app.list.model

import android.content.pm.PackageInfo
import com.absinthe.libchecker.utils.apk.PackageIconKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class AppListRenderStateTest {

  @Test
  fun `merges prepared rows without losing shared render inputs`() {
    val first = itemViewState("1.0")
    val oldIcon = AppListItemIconDisplay(PackageInfo(), PackageIconKey("second:1:0", 40))
    val updatedIcon = AppListItemIconDisplay(PackageInfo(), PackageIconKey("second:2:0", 40))
    val second = itemViewState("2.0").copy(icon = updatedIcon)
    val initial = AppListRenderState(
      pendingIcons = mapOf("second" to oldIcon),
      itemViewStates = mapOf("first" to first),
      fallbackDisplayOptions = 7,
      highlightText = "sample"
    )

    val merged = initial.mergeItemViewStates(mapOf("second" to second))

    assertEquals(listOf("first", "second"), merged.itemViewStates.keys.toList())
    assertSame(first, merged.itemViewStates["first"])
    assertSame(second, merged.itemViewStates["second"])
    assertSame(oldIcon, initial.iconFor("second"))
    assertSame(updatedIcon, merged.iconFor("second"))
    assertNull(merged.pendingIcons["second"])
    assertEquals(7, merged.fallbackDisplayOptions)
    assertEquals("sample", merged.highlightText)
  }

  @Test
  fun `empty row merge reuses render state`() {
    val state = AppListRenderState(highlightText = "sample")

    assertSame(state, state.mergeItemViewStates(emptyMap()))
  }

  private fun itemViewState(versionInfo: String): AppListItemViewState {
    return AppListItemViewState(
      icon = null,
      isPackageMissing = false,
      versionInfo = versionInfo,
      abiInfo = "arm64-v8a",
      accessibilityAbiInfo = "arm64-v8a",
      useDetachedAbiBadges = false,
      abiBadgeRes = 0,
      largeAbiBadgeRes = 0,
      isAbiBadge64Bit = true,
      showMultiArchBadge = false,
      tintAbiLabels = false,
      packageBadge = null
    )
  }
}
