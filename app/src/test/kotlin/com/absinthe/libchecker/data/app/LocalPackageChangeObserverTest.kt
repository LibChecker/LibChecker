package com.absinthe.libchecker.data.app

import android.content.Intent
import com.absinthe.libchecker.domain.app.model.PackageChangeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalPackageChangeObserverTest {
  @Test
  fun `upgrade never publishes a transient removal or install even across batch windows`() {
    assertNull(packageChangeFromBroadcast(Intent.ACTION_PACKAGE_REMOVED, "app", true))
    assertNull(packageChangeFromBroadcast(Intent.ACTION_PACKAGE_ADDED, "app", true))
    assertEquals(PackageChangeState.Replaced("app"), packageChangeFromBroadcast(Intent.ACTION_PACKAGE_REPLACED, "app", false))
  }

  @Test
  fun `standalone install and removal remain distinct`() {
    assertEquals(PackageChangeState.Added("app"), packageChangeFromBroadcast(Intent.ACTION_PACKAGE_ADDED, "app", false))
    assertEquals(PackageChangeState.Removed("app"), packageChangeFromBroadcast(Intent.ACTION_PACKAGE_REMOVED, "app", false))
  }
}
