package com.absinthe.libchecker.domain.app.detail.action

import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.detail.model.OverlayTargetPackageDisplay
import com.absinthe.libchecker.domain.app.detail.related.RelatedAppDisplayData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class OverlayTargetPackageDisplayTest {

  @Test
  fun `builds empty target when overlay target is missing`() {
    assertEquals(
      OverlayTargetPackageDisplay.Empty,
      buildOverlayTargetPackageDisplay(targetPackageName = null, targetApp = null)
    )
  }

  @Test
  fun `keeps target package name when related app is unavailable`() {
    assertEquals(
      OverlayTargetPackageDisplay.PackageName("target.package"),
      buildOverlayTargetPackageDisplay(
        targetPackageName = "target.package",
        targetApp = null
      )
    )
  }

  @Test
  fun `uses the resolved app for a related target`() {
    val relatedApp = relatedApp()
    val standard = buildOverlayTargetPackageDisplay(
      targetPackageName = relatedApp.packageName,
      targetApp = relatedApp
    ) as OverlayTargetPackageDisplay.RelatedApp
    assertSame(relatedApp, standard.data)
  }

  private fun relatedApp(): RelatedAppDisplayData {
    val item = testItem(packageName = "target.package")
    return RelatedAppDisplayData(
      item = item,
      packageInfo = null,
      packageName = item.packageName,
      label = "Target",
      versionInfo = "1.0 (1)",
      abiInfo = "arm64-v8a",
      abiBadgeRes = null
    )
  }

  private fun testItem(packageName: String): LCItem {
    return LCItem(
      packageName = packageName,
      label = "Overlay",
      versionName = "1.0",
      versionCode = 1,
      installedTime = 0,
      lastUpdatedTime = 0,
      isSystem = false,
      abi = 0,
      features = 0,
      targetApi = 35,
      variant = 0
    )
  }
}
