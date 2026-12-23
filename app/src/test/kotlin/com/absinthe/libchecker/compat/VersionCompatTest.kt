package com.absinthe.libchecker.compat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionCompatTest {
  @Test
  fun domesticOplusAreaForcesFeedbackRegardlessOfBrand() {
    val properties = mapOf("ro.oplus.image.system_ext.area" to "domestic")
    assertTrue(VersionCompat.shouldForceClipboardToast("OPPO", properties::get))
    assertTrue(VersionCompat.shouldForceClipboardToast("OnePlus", properties::get))
    assertFalse(VersionCompat.shouldForceClipboardToast("OPPO") { "overseas" })
  }

  @Test
  fun honorRequiresAnExplicitChineseRegion() {
    val properties = mapOf("ro.hw.country" to "cn")
    assertTrue(VersionCompat.shouldForceClipboardToast("HONOR", properties::get))
    assertTrue(VersionCompat.shouldForceClipboardToast("Honor") { "CN" })
    assertFalse(VersionCompat.shouldForceClipboardToast("HONOR") { "eu" })
    assertFalse(VersionCompat.shouldForceClipboardToast("HONOR") { null })
    assertFalse(VersionCompat.shouldForceClipboardToast("HONOR") { "" })
    assertFalse(VersionCompat.shouldForceClipboardToast("HUAWEI", properties::get))
  }
}
