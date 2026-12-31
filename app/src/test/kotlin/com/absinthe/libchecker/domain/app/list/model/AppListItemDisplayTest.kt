package com.absinthe.libchecker.domain.app.list.model

import android.content.pm.PackageInfo
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.app.list.AndroidAppListIcon
import com.absinthe.libchecker.utils.apk.PackageIconKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class AppListItemDisplayTest {

  @Test
  fun createsRenderableDisplayForAppListItem() {
    val icon = AndroidAppListIcon(PackageInfo(), PackageIconKey("example:1:0", 40))
    val viewState = newViewState(
      icon = icon,
      versionInfo = "2.5.5 (2761)",
      showFrozenBadge = true
    )

    val display = AppListItemDisplay.create(
      label = "LibChecker",
      packageName = "com.absinthe.libchecker",
      viewState = viewState,
      showMissingPackageStrikeThrough = true,
      chips = listOf("VoIP Service Kit", "Security Paste View")
    )

    assertSame(icon, display.icon)
    assertEquals("LibChecker", display.identity.label)
    assertEquals("com.absinthe.libchecker", display.identity.packageName)
    assertTrue(display.identity.showMissingPackageStrikeThrough)
    assertEquals(
      "LibChecker, com.absinthe.libchecker, 2.5.5 (2761), arm64-v8a, Target: 37",
      display.identity.contentDescription
    )
    assertEquals("2.5.5 (2761)", display.metadata.versionInfo)
    assertEquals(true, display.metadata.showFrozenBadge)
    assertEquals(listOf("VoIP Service Kit", "Security Paste View"), display.chips)
  }

  @Test
  fun usesPreparedIconWhileMetadataStateIsPending() {
    val icon = AndroidAppListIcon(PackageInfo(), PackageIconKey("example:1:0", 40))

    val display = AppListItemDisplay.create(
      label = "Example app",
      packageName = "com.example.app",
      viewState = newViewState(),
      icon = icon,
      showMissingPackageStrikeThrough = false
    )

    assertSame(icon, display.icon)
  }

  @Test
  fun keepsExampleItemOnPlaceholderIcon() {
    val display = AppListItemDisplay.create(
      label = "Example",
      packageName = Constants.EXAMPLE_PACKAGE,
      viewState = newViewState(),
      showMissingPackageStrikeThrough = false
    )

    assertNull(display.icon)
    assertFalse(display.identity.showMissingPackageStrikeThrough)
  }

  private fun newViewState(
    icon: AppListItemIconDisplay? = null,
    versionInfo: String = "",
    showFrozenBadge: Boolean = false
  ): AppListItemViewState {
    return AppListItemViewState(
      icon = icon,
      isPackageMissing = false,
      versionInfo = versionInfo,
      abiInfo = "arm64-v8a, Target: 37",
      accessibilityAbiInfo = "arm64-v8a, Target: 37",
      useDetachedAbiBadges = false,
      badgeAbi = null,
      isAbiBadge64Bit = true,
      showMultiArchBadge = false,
      tintAbiLabels = false,
      showFrozenBadge = showFrozenBadge
    )
  }
}
