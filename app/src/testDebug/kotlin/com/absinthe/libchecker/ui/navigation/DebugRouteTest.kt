package com.absinthe.libchecker.ui.navigation

import com.absinthe.libchecker.annotation.PERMISSION
import com.absinthe.libchecker.constant.options.LibReferenceOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DebugRouteTest {
  private val permissions = DebugRoute("detail", "com.example", "permission", null, null)

  @Test
  fun sameCategoryMapsToDistinctDetailAndStatisticsIds() {
    assertTrue(permissions.valid())
    assertEquals(PERMISSION, permissions.category?.type)
    val stats = permissions.copy(page = "statistics", pkg = null)
    assertTrue(stats.valid())
    assertEquals(LibReferenceOptions.PERMISSIONS, stats.category?.option)
    assertFalse(stats.copy(tab = "dex").valid())
    assertFalse(permissions.copy(tab = "action").valid())
  }

  @Test
  fun onlyClickableRowsAcceptInfo() {
    val info = permissions.copy(item = "android.permission.INTERNET", open = "info")
    assertTrue(info.valid())
    assertFalse(info.copy(item = null).valid())
    assertFalse(info.copy(tab = "metadata").valid())
    assertFalse(info.copy(tab = "dex").valid())
    assertFalse(permissions.copy(tab = "dex").valid())
    assertTrue(permissions.copy(tab = "signatures").valid())
    assertFalse(info.copy(tab = "signatures").valid())
    assertFalse(info.copy(tab = null).valid())
    assertFalse(info.copy(open = "share").valid())
  }

  @Test
  fun snapshotRangesRequireAnExistingDirectionAndNeverAcceptArchivePaths() {
    val snapshot = DebugRoute("snapshot", null, null, null, null)
    val change = snapshot.copy(pkg = "com.example", from = "1700000000000")
    assertTrue(snapshot.valid())
    assertTrue(change.valid())
    assertTrue(change.copy(from = "latest").valid())
    assertTrue(change.copy(to = "1700000000001").valid())
    assertFalse(change.copy(to = change.from).valid())
    assertFalse(change.copy(to = "1699999999999").valid())
    assertFalse(change.copy(from = "latest", to = "1700000000001").valid())
    assertFalse(change.copy(from = null).valid())
    assertFalse(snapshot.copy(to = "1700000000001").valid())
    for (invalid in listOf("0", "-1", "9223372036854775808", "file:///x.apk")) {
      assertFalse(snapshot.copy(from = invalid).valid())
    }
    assertFalse(permissions.copy(from = "latest").valid())
    assertFalse(change.copy(page = "history").valid())
  }

  @Test
  fun onlyTheApkRouteAcceptsAnOpaqueUploadKey() {
    val apk = DebugRoute("apk", null, null, null, null, upload = "local-42")
    assertTrue(apk.valid())
    assertFalse(apk.copy(upload = null).valid())
    assertFalse(apk.copy(upload = "../data").valid())
    assertFalse(apk.copy(upload = "content://external/path").valid())
    assertFalse(apk.copy(pkg = "com.example").valid())
    assertFalse(apk.copy(page = "track").valid())
    assertTrue(apk.copy(page = "track", upload = null).valid())
  }

  @Test
  fun malformedRequestsDoNotFallBackToOtherPages() {
    val reference = DebugRoute("reference", null, "native", "libc++_shared.so", null)
    assertTrue(reference.valid())
    assertFalse(reference.copy(item = " ").valid())
    assertFalse(reference.copy(tab = "unknown").valid())
    assertFalse(reference.copy(tab = "uid").valid())
    assertFalse(reference.copy(tab = "package").valid())
    assertFalse(permissions.copy(pkg = "../file.apk").valid())
    assertFalse(DebugRoute("restore", null, null, null, null).valid())
    assertFalse(DebugRoute("settings", null, "unknown", null, null).valid())
  }
}
