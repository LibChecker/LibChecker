package com.absinthe.libchecker.domain.snapshot.list.capture

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.TransactionTooLargeException
import androidx.room3.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.data.snapshot.FileSnapshotCaptureStage
import com.absinthe.libchecker.data.snapshot.LocalSnapshotRepository
import com.absinthe.libchecker.data.snapshot.ProtoSnapshotArchiveCodec
import com.absinthe.libchecker.database.LCDatabase
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotCaptureSource
import com.absinthe.libchecker.domain.snapshot.SnapshotItemFactory
import com.absinthe.libchecker.domain.snapshot.SnapshotRead
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotSettingsRepository
import com.absinthe.libchecker.domain.snapshot.backup.archive.SnapshotArchiveUseCase
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelection
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelectionRepository
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotWrites
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.RefreshSnapshotRepresentativeAppsUseCase
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.SelectSnapshotRepresentativeAppsUseCase
import com.absinthe.libchecker.utils.extensions.getPackageSize
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.Proxy
import kotlinx.coroutines.CancellationException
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
  fun unchangedPackagesReuseCompleteRowsWithOneSummaryRead() = runBlocking {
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

  @Test
  fun transientActivityReadKeepsAll101PackagesInOrder() = runBlocking {
    verifyRecovery(Failure.ACTIVITIES)
  }

  @Test
  fun failedReadsAcrossThreeBatchesShareOneInventoryRefresh() = runBlocking {
    verifyRecovery(Failure.BINDER, setOf(49, 50, 100))
  }

  @Test
  fun removalAfterTheSharedRefreshRequiresOneFinalPackageProbe() = runBlocking {
    verifyRecovery(Failure.LATE_REMOVAL, setOf(49, 100))
    verifyRecovery(Failure.LATE_PROBE_ERROR, setOf(49, 100))
  }

  @Test
  fun onlyConfirmedRemovalMayLeaveAGap() = runBlocking {
    verifyRecovery(Failure.REMOVED)
    verifyRecovery(Failure.MISSING_FROM_LIST)
    verifyRecovery(Failure.PROBE_ERROR)
  }

  @Test
  fun persistentIncompleteReadsAndCancellationNeverPublishOrPrune() = runBlocking {
    verifyRecovery(Failure.PERSISTENT)
    verifyRecovery(Failure.BAD_ABI)
    verifyRecovery(Failure.CANCELLED)
    verifyRecovery(Failure.RETRY_CANCELLED)
  }

  @Test
  fun unavailableStatsRemainRetryableAndRespectReplacementAndRetention() = runBlocking {
    verifyRecovery(Failure.STATS_APPEND)
    verifyRecovery(Failure.STATS_REPLACE)
    verifyRecovery(Failure.STATS_RETAIN)
    verifyRecovery(Failure.STATS_BOTH)
  }

  private enum class Failure {
    ACTIVITIES,
    BINDER,
    REMOVED,
    MISSING_FROM_LIST,
    PROBE_ERROR,
    LATE_REMOVAL,
    LATE_PROBE_ERROR,
    PERSISTENT,
    BAD_ABI,
    CANCELLED,
    RETRY_CANCELLED,
    STATS_APPEND,
    STATS_REPLACE,
    STATS_RETAIN,
    STATS_BOTH
  }

  private suspend fun verifyRecovery(failure: Failure, changed: Set<Int> = setOf(55)) {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val database = Room.inMemoryDatabaseBuilder(context, LCDatabase::class.java).build()
    try {
      val dao = database.lcDao()
      val repository = LocalSnapshotRepository(dao)
      val original = packages()
      val oldRows = original.map { previous(it).copy(id = null) }
      dao.insertSnapshots(oldRows)
      dao.insert(TimeStampItem(1, null, null))
      val previous = dao.getSnapshots(1)
      val file = File(temp.root, "baseline")
      val baseline = SnapshotCaptureBaseline(file)
      baseline.capture(1) {}
      val selection = SnapshotSelection(object : SnapshotSelectionRepository {
        override var currentTimestamp = 1L
      })
      val missing = failure in setOf(Failure.REMOVED, Failure.MISSING_FROM_LIST, Failure.PROBE_ERROR)
      val append = failure == Failure.STATS_APPEND
      val failedRetry = failure in setOf(Failure.PERSISTENT, Failure.BAD_ABI, Failure.LATE_REMOVAL, Failure.LATE_PROBE_ERROR)
      val shouldFail = failure in setOf(
        Failure.PERSISTENT,
        Failure.BAD_ABI,
        Failure.CANCELLED,
        Failure.RETRY_CANCELLED,
        Failure.PROBE_ERROR,
        Failure.LATE_PROBE_ERROR
      )
      val reads = mutableListOf<Int>()
      var refreshes = 0
      var probes = 0
      val changedNames = changed.map { original[it].packageName }.toSet()
      changed.forEach { original[it].versionCode++ }
      val fresh = original.associateBy { it.packageName }
      val inventory = fake<InstalledAppRepository> { method, args ->
        check(method == "refreshApplicationMap")
        assertEquals(fresh.keys, args[0])
        refreshes++
        if (missing) fresh - changedNames else fresh
      }
      val factory = object : SnapshotItemFactory {
        override fun create(packageManager: PackageManager, packageInfo: PackageInfo): SnapshotRead {
          val index = original.indexOf(packageInfo)
          val first = index !in reads
          reads += index
          val row = oldRows[index].copy(versionCode = 2)
          return when (failure) {
            Failure.CANCELLED -> throw CancellationException("cancelled read")

            Failure.RETRY_CANCELLED -> if (first) throw TransactionTooLargeException() else throw CancellationException("cancelled retry")

            Failure.LATE_REMOVAL, Failure.LATE_PROBE_ERROR -> {
              if (index == 100) {
                assertEquals(1, refreshes)
                throw PackageManager.NameNotFoundException()
              }
              if (first) throw TransactionTooLargeException() else SnapshotRead(row)
            }

            Failure.PERSISTENT -> SnapshotRead(row, activitiesComplete = false)

            Failure.BAD_ABI -> SnapshotRead(row.copy(abi = -1))

            Failure.STATS_APPEND, Failure.STATS_REPLACE, Failure.STATS_RETAIN, Failure.STATS_BOTH ->
              SnapshotRead(row.copy(dexStatsAvailable = false))

            Failure.ACTIVITIES -> SnapshotRead(row, activitiesComplete = !first)

            Failure.BINDER -> if (first) throw TransactionTooLargeException() else SnapshotRead(row)

            else -> if (first) throw PackageManager.NameNotFoundException() else SnapshotRead(row)
          }
        }
      }
      val capture = CaptureInstalledSnapshotUseCase(
        context.packageManager,
        repository,
        inventory,
        factory,
        { name ->
          probes++
          if (failure == Failure.LATE_REMOVAL || failure == Failure.LATE_PROBE_ERROR) assertEquals(original.last().packageName, name)
          when (failure) {
            Failure.PROBE_ERROR, Failure.LATE_PROBE_ERROR -> throw SecurityException("unavailable")
            Failure.REMOVED, Failure.LATE_REMOVAL -> null
            else -> fresh.getValue(name)
          }
        },
        selection,
        fake<SnapshotSettingsRepository> { method, _ ->
          check(method == "getAutoRemoveThreshold")
          if (append || failure == Failure.STATS_REPLACE) 0 else 1
        },
        RefreshSnapshotRepresentativeAppsUseCase(repository, SelectSnapshotRepresentativeAppsUseCase()),
        baseline
      ) { FileSnapshotCaptureStage(File(temp.root, "stage")) }
      val drop = if (append || failure == Failure.STATS_RETAIN) null else SnapshotWrites.target(1)
      var committed: Long? = null
      val result = runCatching {
        capture(CaptureInstalledSnapshotUseCase.Request(original, drop, emptyMap(), 2), { committed = it }) {}
      }
      if (shouldFail) {
        val error = result.exceptionOrNull()
        when (failure) {
          Failure.CANCELLED, Failure.RETRY_CANCELLED -> assertTrue(error is CancellationException)
          Failure.PROBE_ERROR, Failure.LATE_PROBE_ERROR -> assertTrue(error is SecurityException)
          else -> assertTrue(error is IllegalStateException)
        }
        assertNull(committed)
        assertEquals(1L, selection.getCurrentTimestamp())
        assertEquals(previous, dao.getSnapshots())
        assertEquals(listOf(1L), dao.getTimeStamps().map { it.timestamp })
        assertNull(dao.pendingPublication())
      } else {
        assertEquals(101, result.getOrThrow().processedCount)
        assertEquals(2L, committed)
        assertEquals(2L, selection.getCurrentTimestamp())
        val saved = dao.getSnapshots(2).sortedBy { it.id }
        val statsUnavailable = failure in setOf(Failure.STATS_APPEND, Failure.STATS_REPLACE, Failure.STATS_RETAIN, Failure.STATS_BOTH)
        val expected = oldRows.mapIndexedNotNull { index, row ->
          when {
            index !in changed -> row.copy(timeStamp = 2)
            failure == Failure.REMOVED || (failure == Failure.LATE_REMOVAL && index == 100) -> null
            else -> row.copy(versionCode = 2, timeStamp = 2, dexStatsAvailable = !statsUnavailable)
          }
        }
        assertEquals(expected, saved.map { it.copy(id = null) })
        if (statsUnavailable) assertTrue(!saved[55].isReusableForCapture(original[55]))
        if (append) {
          assertEquals(previous, dao.getSnapshots(1))
        } else {
          assertTrue(dao.getSnapshots(1).isEmpty())
        }
      }
      assertEquals(if (failure == Failure.CANCELLED) 0 else 1, refreshes)
      assertEquals(if (missing || failedRetry) 1 else 0, probes)
      val attempts = if (failure in setOf(Failure.CANCELLED, Failure.REMOVED, Failure.PROBE_ERROR)) 1 else 2
      assertEquals(changed.associateWith { attempts }, reads.groupingBy { it }.eachCount())
      val line = "LCBench scenario=snapshot_recovery fault=$failure packages=101 reads=${reads.size} refreshes=$refreshes probes=$probes published=${dao.getSnapshots(2).size}"
      InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply { putString("stream", "$line\n") })
    } finally {
      database.close()
    }
  }

  private fun packages() = List(101) { index ->
    PackageInfo().apply {
      packageName = "com.example.batch$index"
      versionCode = 1
      firstInstallTime = 1
      lastUpdateTime = 1
      applicationInfo = ApplicationInfo(InstrumentationRegistry.getInstrumentation().targetContext.applicationInfo)
    }
  }

  private fun previous(info: PackageInfo) = SnapshotItem(
    id = 42, packageName = info.packageName, timeStamp = 1, label = "Example", versionName = "1", versionCode = 1,
    isArchived = false, installedTime = 1, lastUpdatedTime = 1, isSystem = false, abi = 0, targetApi = 35,
    nativeLibs = "native payload", services = "service payload", activities = "[]", receivers = "[]",
    providers = "[]", permissions = "[]", metadata = "metadata payload", packageSize = info.getPackageSize(true),
    compileSdk = 35, minSdk = 24, statsVersion = SnapshotItem.CURRENT_STATS_VERSION, dexStatsAvailable = true, resourceStatsAvailable = true
  )

  private suspend fun captureAndVerify(
    hasPreviousSnapshot: Boolean,
    previousIsLocal: Boolean = hasPreviousSnapshot,
    expectedScans: List<Int> = if (previousIsLocal) emptyList() else (0..100).toList(),
    summaryFallback: Boolean = false,
    changePackages: (List<PackageInfo>) -> Unit = {}
  ) {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val packages = packages()
    val oldRows = packages.associate { it.packageName to previous(it) }
    changePackages(packages)
    var reads = 0
    var missingSource = false
    val scannedPackages = mutableListOf<String>()
    val database = Room.inMemoryDatabaseBuilder(context, LCDatabase::class.java).build()
    try {
      val dao = database.lcDao()
      val local = LocalSnapshotRepository(dao)
      if (previousIsLocal) {
        dao.insertSnapshots(
          oldRows.values.reversed().map { row ->
            if (summaryFallback && row.packageName == packages.first().packageName) {
              row.copy(id = null, nativeLibs = "")
            } else {
              row.copy(id = null)
            }
          }
        )
        // The original capture selected the first row even with duplicate names.
        dao.insert(oldRows.values.first().copy(id = null, label = "Later duplicate"))
      }
      val original = dao.getSnapshots(1)
      val repository = object : SnapshotRepository by local {
        override suspend fun getCaptureSources(timestamp: Long): List<SnapshotCaptureSource> {
          assertEquals(1L, timestamp)
          reads++
          return local.getCaptureSources(timestamp)
        }

        override suspend fun copySnapshotRows(previous: Long, sourceIds: List<Long>, timestamp: Long) {
          local.copySnapshotRows(previous, if (missingSource) sourceIds.map { if (it == 63L) -1L else it } else sourceIds, timestamp)
        }

        override suspend fun getSnapshots(timestamp: Long, packageNames: List<String>): List<SnapshotItem> {
          error("Capture should not load full payloads")
        }

        override suspend fun insertSnapshots(items: List<SnapshotItem>) {
          check(items.none { it.timeStamp == 2L }) { "Unexpected staged copy" }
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
        fake<InstalledAppRepository> { method, _ ->
          check(method == "refreshApplicationMap") { "Unexpected package lookup: $method" }
          emptyMap<String, PackageInfo>()
        },
        fake<SnapshotItemFactory> { method, args ->
          check(method == "create")
          scannedPackages.add((args[1] as PackageInfo).packageName)
          throw PackageManager.NameNotFoundException()
        },
        { null },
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
        assertEquals(original, dao.getSnapshots(1))
        assertTrue(dao.getSnapshots(2).isEmpty())
        missingSource = true
        val failure = runCatching { useCase(request) {} }.exceptionOrNull()
        assertEquals("Missing snapshot source row", failure?.message)
        missingSource = false
        assertEquals(original, dao.getSnapshots(1))
        assertTrue(dao.getSnapshots(2).isEmpty())
        assertTrue(database.lcDao().getTimeStamps().isEmpty())
        assertEquals(1L, selection.currentTimestamp)
        reads = 0
      }
      val result = useCase(request) {}

      assertEquals(if (previousIsLocal) 1 else 0, reads)
      val expectedNames = expectedScans.map { packages[it].packageName }
      assertEquals(expectedNames, scannedPackages)
      // Lookups return null to model packages disappearing during capture.
      val reused = packages.map { it.packageName }.filterNot { it in expectedNames }
      val saved = dao.getSnapshots(2).sortedBy { it.id }
      assertEquals(reused, saved.map { it.packageName })
      assertEquals(
        refresh.forCapture(local.getSnapshotSummaries(2), local.getSnapshotSummaries(1)),
        local.getTimeStamp(2)?.topApps
      )
      assertEquals(101, result.processedCount)
      assertEquals(2L, selection.currentTimestamp)
      saved.forEach { row ->
        assertEquals(oldRows.getValue(row.packageName).copy(id = row.id, timeStamp = 2), row)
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
