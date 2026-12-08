package com.absinthe.libchecker.services

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageInfo
import android.os.IBinder
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.app.repository.PackageListLoadException
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class ShootServiceFailureInstrumentedTest {

  @Test
  @Suppress("DEPRECATION")
  fun failedPackageScanNotifiesListenerAndClearsShootingState() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    // A reused service may already hold the real repository through lazy injection.
    assertFalse(
      "Close any existing snapshot screen before running this test",
      context.getSystemService(ActivityManager::class.java).getRunningServices(Int.MAX_VALUE)
        .any { it.service.className == ShootService::class.java.name }
    )
    assertFalse(ShootService.coordinator.state.value is CaptureState.Active)

    val koin = GlobalContext.get()
    val original = koin.get<InstalledAppRepository>()
    val enteredScan = CountDownLatch(1)
    val releaseScan = CountDownLatch(1)
    val repository = object : InstalledAppRepository by original {
      override fun getApplicationList(forceUpdate: Boolean): List<PackageInfo> {
        enteredScan.countDown()
        releaseScan.await(10, TimeUnit.SECONDS)
        throw PackageListLoadException(IOException("Injected package scan failure"))
      }
    }
    koin.declare<InstalledAppRepository>(repository)
    try {
      val id = requireNotNull(ShootService.request(context, false))
      assertTrue("Injected repository was not called", enteredScan.await(10, TimeUnit.SECONDS))
      assertNull(ShootService.request(context, true))
      releaseScan.countDown()
      val finished = runBlocking {
        withTimeout(10000) {
          ShootService.coordinator.state.first { it is CaptureState.Finished && it.requestId == id }
        }
      }
      assertEquals(CaptureState.Finished(id, null), finished)
    } finally {
      releaseScan.countDown()
      koin.declare<InstalledAppRepository>(original)
    }
  }
}
