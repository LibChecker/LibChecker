package com.absinthe.libchecker.domain.app.detail.action

import android.content.pm.ApplicationInfo
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppInstallSourceDetailsTest {
  @Test
  fun updatedSystemAppStopsBeingTheFactoryVersionUntilUpdatesAreRemoved() {
    val app = ApplicationInfo().apply {
      flags = ApplicationInfo.FLAG_INSTALLED or ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_HAS_CODE
    }
    assertTrue(app.isFactorySystemApp())

    app.flags = app.flags or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
    assertFalse(app.isFactorySystemApp())

    app.flags = app.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP.inv()
    app.enabled = false
    assertTrue(app.isFactorySystemApp())
  }

  @Test
  fun ordinaryAppWithoutInstallerIsNotEvidenceOfPreinstallation() {
    val app = ApplicationInfo().apply { flags = ApplicationInfo.FLAG_INSTALLED or ApplicationInfo.FLAG_HAS_CODE }
    assertFalse(app.isFactorySystemApp())
  }
}
