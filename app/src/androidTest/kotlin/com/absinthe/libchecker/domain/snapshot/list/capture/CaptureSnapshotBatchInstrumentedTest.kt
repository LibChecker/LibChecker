package com.absinthe.libchecker.domain.snapshot.list.capture

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.room3.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.data.snapshot.FileSnapshotCaptureStage
import com.absinthe.libchecker.data.snapshot.LocalSnapshotRepository
import com.absinthe.libchecker.data.snapshot.ProtoSnapshotArchiveCodec
import com.absinthe.libchecker.database.LCDatabase
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotSettingsRepository
import com.absinthe.libchecker.domain.snapshot.backup.archive.SnapshotArchiveUseCase
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelection
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelectionRepository
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.RefreshSnapshotRepresentativeAppsUseCase
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.SelectSnapshotRepresentativeAppsUseCase
import com.absinthe.libchecker.utils.extensions.getPackageSize
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@Suppress("DEPRECATION")
class CaptureSnapshotBatchInstrumentedTest {
  @get:Rule
  val temp = TemporaryFolder(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)

  @Test
  fun unchangedPackagesReuseCompleteRowsWithOneReadPerBatch() = runBlocking {
    captureAndVerify(hasPreviousSnapshot = true)
  }

  @Test
  fun summaryFallbackIsRescannedWhileRealEmptyArraysRemainReusable() = runBlocking {
    captureAndVerify(hasPreviousSnapshot = true, expectedScans = listOf(0), summaryFallback = true)
  }

  @Test
  fun firstCaptureScansPackagesWithoutReadingPreviousRows() = runBlocking {
    captureAndVerify(hasPreviousSnapshot = false)
  }

  @Test
  fun restoredSelectionIsRescannedEvenWhenPackageMetadataMatches() = runBlocking {
    captureAndVerify(hasPreviousSnapshot = true, previousIsLocal = false)
  }

  @Test
  fun reinstallAndUpdateAcrossBatchBoundaryRescanOnlyChangedPackages() = runBlocking {
    captureAndVerify(hasPreviousSnapshot = true, expectedScans = listOf(49, 50, 100)) { packages ->
      packages[49].firstInstallTime++
      packages[50].lastUpdateTime++
      packages[100].versionCode++
    }
  }

  private suspend fun captureAndVerify(
    hasPreviousSnapshot: Boolean,
    previousIsLocal: Boolean = hasPreviousSnapshot,
    expectedScans: List<Int> = if (previousIsLocal) emptyList() else (0..100).toList(),
    summaryFallback: Boolean = false,
    changePackages: (List<PackageInfo>) -> Unit = {}
  ) {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val packages = List(101) { index ->
      PackageInfo().apply {
        packageName = "com.example.batch$index"
        versionCode = 1
        firstInstallTime = 1
        lastUpdateTime = 1
        applicationInfo = ApplicationInfo(context.applicationInfo)
      }
    }
    val oldRows = packages.associate { info ->
      info.packageName to SnapshotItem(
        id = 42,
        packageName = info.packageName,
        timeStamp = 1,
        label = "Example",
        versionName = "1",
        versionCode = 1,
        isArchived = false,
        installedTime = 1,
        lastUpdatedTime = 1,
        isSystem = false,
        abi = 0,
        targetApi = 35,
        nativeLibs = "native payload",
        services = "service payload",
        activities = "[]",
        receivers = "[]",
        providers = "[]",
        permissions = "[]",
        metadata = "metadata payload",
        packageSize = info.getPackageSize(true),
        compileSdk = 35,
        minSdk = 24,
        statsVersion = SnapshotItem.CURRENT_STATS_VERSION,
        dexStatsAvailable = true,
        resourceStatsAvailable = true
      )
    }
    changePackages(packages)
    val readSizes = mutableListOf<Int>()
    val writeSizes = mutableListOf<Int>()
    val saved = mutableListOf<SnapshotItem>()
    val scannedPackages = mutableListOf<String>()
    val database = Room.inMemoryDatabaseBuilder(context, LCDatabase::class.java).build()
    try {
      val local = LocalSnapshotRepository(database.lcDao())
      val repository = object : SnapshotRepository by local {
        override suspend fun getSnapshots(timestamp: Long, packageNames: List<String>): List<SnapshotItem> {
          assertEquals(1L, timestamp)
          readSizes.add(packageNames.size)
          return packageNames.map { name ->
            val row = oldRows.getValue(name)
            if (summaryFallback && name == packages.first().packageName) {
              row.copy(nativeLibs = "", services = "", activities = "", receivers = "", providers = "", permissions = "", metadata = "")
            } else {
              row
            }
          }
        }

        override suspend fun insertSnapshots(items: List<SnapshotItem>) {
          val captured = items.filter { it.timeStamp == 2L }
          if (captured.isNotEmpty()) writeSizes.add(captured.size)
          saved.addAll(captured)
          local.insertSnapshots(items)
        }
      }
      val selection = object : SnapshotSelectionRepository {
        override var currentTimestamp = if (hasPreviousSnapshot) 1L else 0L
      }
      val refresh = RefreshSnapshotRepresentativeAppsUseCase(repository, SelectSnapshotRepresentativeAppsUseCase())
      val file = File(temp.root, "baseline")
      val baseline = SnapshotCaptureBaseline(file)
      if (hasPreviousSnapshot) baseline.capture(1L) {}
      if (hasPreviousSnapshot && !previousIsLocal) {
        val codec = ProtoSnapshotArchiveCodec()
        val archive = ByteArrayOutputStream().also { codec.write(oldRows.values.first(), it) }
        val useCase = SnapshotArchiveUseCase(repository, codec, refresh, baseline, SnapshotSelection(selection)) {
          FileSnapshotCaptureStage(File.createTempFile("archive", ".stage", context.cacheDir))
        }
        val restored = useCase.restore(archive.toByteArray().inputStream())
        selection.currentTimestamp = requireNotNull(restored.latestTimeStamp)
      }
      val useCase = CaptureInstalledSnapshotUseCase(
        context.packageManager,
        repository,
        fake<InstalledAppRepository> { method, args ->
          check(method == "getPackageInfo") { "Unexpected package lookup: $method" }
          scannedPackages.add(args[0] as String)
          null
        },
        SnapshotSelection(selection),
        fake<SnapshotSettingsRepository> { method, _ ->
          check(method == "getAutoRemoveThreshold")
          0
        },
        refresh,
        SnapshotCaptureBaseline(file)
      ) { FileSnapshotCaptureStage(File(temp.root, "stage")) }

      val request = CaptureInstalledSnapshotUseCase.Request(packages, null, emptyMap(), 2)
      if (previousIsLocal && expectedScans.isEmpty()) {
        val interrupted = runCatching {
          useCase(request) { progress ->
            if (progress.count >= 60) error("Interrupted after first staged batch")
          }
        }
        assertEquals("Interrupted after first staged batch", interrupted.exceptionOrNull()?.message)
        assertTrue(database.lcDao().getSnapshots().isEmpty())
        assertTrue(database.lcDao().getTimeStamps().isEmpty())
        assertEquals(1L, selection.currentTimestamp)
        readSizes.clear()
      }
      val result = useCase(request) {}

      val expectedBatchSizes = if (previousIsLocal) listOf(50, 50, 1) else emptyList()
      assertEquals(expectedBatchSizes, readSizes)
      val expectedNames = expectedScans.map { packages[it].packageName }
      assertEquals(expectedNames, scannedPackages)
      // Lookups return null to model packages disappearing during capture.
      val reused = packages.map { it.packageName }.filterNot { it in expectedNames }
      assertEquals(reused, saved.map { it.packageName })
      assertEquals(reused.chunked(50).map { it.size }, writeSizes)
      assertEquals(101, result.processedCount)
      assertEquals(2L, selection.currentTimestamp)
      saved.forEach { row ->
        assertNull(row.id)
        assertEquals(oldRows.getValue(row.packageName).copy(id = null, timeStamp = 2), row)
      }
    } finally {
      database.close()
    }
  }

  private inline fun <reified T> fake(crossinline invoke: (String, Array<out Any?>) -> Any?): T {
    return Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
      invoke(method.name, args.orEmpty())
    } as T
  }
}
