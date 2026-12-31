package com.absinthe.libchecker.services

import android.app.ActivityManager
import android.content.Intent
import android.content.pm.PackageInfo
import androidx.room3.Room
import androidx.test.core.os.Parcelables
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.data.snapshot.FileSnapshotCaptureStage
import com.absinthe.libchecker.data.snapshot.LocalSnapshotRepository
import com.absinthe.libchecker.data.snapshot.findInstalledSnapshotPackage
import com.absinthe.libchecker.database.LCDatabase
import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.app.repository.PackageListLoadException
import com.absinthe.libchecker.domain.snapshot.SnapshotSettingsRepository
import com.absinthe.libchecker.domain.snapshot.list.capture.CaptureInstalledSnapshotUseCase
import com.absinthe.libchecker.domain.snapshot.list.capture.SnapshotCaptureBaseline
import com.absinthe.libchecker.domain.snapshot.list.model.CaptureState
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelection
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelectionRepository
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.RefreshSnapshotRepresentativeAppsUseCase
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.SelectSnapshotRepresentativeAppsUseCase
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.uuid.Uuid
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class ShootServiceFailureInstrumentedTest {

  // Capture completion can precede stopSelfResult and destruction of the previous service.
  @Before
  fun awaitPreviousCapture() = runBlocking {
    awaitStopped()
    assertFalse(ShootService.coordinator.state.value is CaptureState.Active)
  }

  @Suppress("DEPRECATION")
  private suspend fun awaitStopped() = withTimeout(10000) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val manager = instrumentation.targetContext.getSystemService(ActivityManager::class.java)
    while (manager.getRunningServices(Int.MAX_VALUE).any { it.service.className == ShootService::class.java.name }) {
      delay(20)
    }
    instrumentation.waitForIdleSync()
  }

  @Test
  fun failedPackageScanNotifiesListenerAndClearsShootingState() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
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
      val id = requireNotNull(ShootService.request(context, null))
      assertTrue("Injected repository was not called", enteredScan.await(10, TimeUnit.SECONDS))
      assertNull(ShootService.request(context, null))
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

  @Test
  fun overBudgetCapturePublishesAndAppliesRetention() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val koin = GlobalContext.get()
    val original = koin.get<InstalledAppRepository>()
    val originalCapture = koin.get<CaptureInstalledSnapshotUseCase>()
    // PackageManager may reuse both PackageInfo and its nested ApplicationInfo across tests.
    val info = Parcelables.forceParcel(context.packageManager.getPackageInfo(context.packageName, 0), PackageInfo.CREATOR)
    // Exceed the statistics budget without also failing the independent native scan.
    val testApk = InstrumentationRegistry.getInstrumentation().context.applicationInfo.sourceDir
    info.splitNames = Array(64) { "feature$it" }
    info.applicationInfo!!.splitSourceDirs = Array(64) { testApk }
    val apps = object : InstalledAppRepository by original {
      override fun getApplicationList(forceUpdate: Boolean) = listOf(info)
      override fun refreshApplicationMap(knownPackages: Set<String>) = mapOf(info.packageName to info)
    }
    val settings = object : SnapshotSettingsRepository by koin.get<SnapshotSettingsRepository>() {
      override var autoRemoveThreshold = 1
    }
    val selection = SnapshotSelection(object : SnapshotSelectionRepository {
      override var currentTimestamp = 1L
    })
    val database = Room.inMemoryDatabaseBuilder(context, LCDatabase::class.java).build()
    val repository = LocalSnapshotRepository(database.lcDao())
    val capture = CaptureInstalledSnapshotUseCase(
      context.packageManager,
      repository,
      apps,
      koin.get(),
      { info },
      selection,
      settings,
      RefreshSnapshotRepresentativeAppsUseCase(repository, SelectSnapshotRepresentativeAppsUseCase()),
      SnapshotCaptureBaseline(File("/data/local/tmp/lc-limit-${Uuid.random()}"))
    ) { FileSnapshotCaptureStage(File.createTempFile("capture", ".stage", context.cacheDir)) }
    try {
      repository.insertTimeStamp(TimeStampItem(1, null, null))
      koin.declare<InstalledAppRepository>(apps)
      koin.declare(capture)
      val id = requireNotNull(ShootService.request(context, null))
      val finished = withTimeout(10000) {
        ShootService.coordinator.state.first { it is CaptureState.Finished && it.requestId == id }
      } as CaptureState.Finished
      val timestamp = requireNotNull(finished.timestamp)
      assertEquals(listOf(timestamp), repository.getTimeStamps().map { it.timestamp })
      assertEquals(timestamp, selection.getCurrentTimestamp())
      assertTrue(!repository.getSnapshots(timestamp).single().dexStatsAvailable)
    } finally {
      koin.declare(originalCapture)
      koin.declare(original)
      database.close()
    }
  }

  @Test
  fun stoppingAfterCommitReportsPublishedTimestamp() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val koin = GlobalContext.get()
    val originalApps = koin.get<InstalledAppRepository>()
    val originalCapture = koin.get<CaptureInstalledSnapshotUseCase>()
    val apps = object : InstalledAppRepository by originalApps {
      override fun getApplicationList(forceUpdate: Boolean) = emptyList<PackageInfo>()
    }
    val settings = object : SnapshotSettingsRepository by koin.get<SnapshotSettingsRepository>() {
      override var autoRemoveThreshold = 0
    }
    val committed = CountDownLatch(1)
    val release = CountDownLatch(1)
    val selection = SnapshotSelection(object : SnapshotSelectionRepository {
      override var currentTimestamp = 0L
        set(value) {
          field = value
          committed.countDown()
          check(release.await(20, TimeUnit.SECONDS))
        }
    })
    val database = Room.inMemoryDatabaseBuilder(context, LCDatabase::class.java).build()
    val repository = LocalSnapshotRepository(database.lcDao())
    val baseline = File.createTempFile("capture", ".baseline", context.cacheDir)
    val capture = CaptureInstalledSnapshotUseCase(
      context.packageManager,
      repository,
      apps,
      koin.get(),
      ::findInstalledSnapshotPackage,
      selection,
      settings,
      RefreshSnapshotRepresentativeAppsUseCase(repository, SelectSnapshotRepresentativeAppsUseCase()),
      SnapshotCaptureBaseline(baseline)
    ) { FileSnapshotCaptureStage(File.createTempFile("capture", ".stage", context.cacheDir)) }
    try {
      koin.declare<InstalledAppRepository>(apps)
      koin.declare(capture)
      val id = requireNotNull(ShootService.request(context, null))
      assertTrue(committed.await(10, TimeUnit.SECONDS))
      assertTrue(context.stopService(Intent(context, ShootService::class.java)))
      awaitStopped()
      release.countDown()
      val finished = withTimeout(10000) {
        ShootService.coordinator.state.first { it is CaptureState.Finished && it.requestId == id }
      }
      assertEquals(CaptureState.Finished(id, repository.getTimeStamps().single().timestamp), finished)
    } finally {
      release.countDown()
      koin.declare(originalCapture)
      koin.declare(originalApps)
      database.close()
      baseline.delete()
    }
  }
}
