package com.absinthe.libchecker.domain.snapshot.comparison.presentation

import android.net.Uri
import android.os.Looper
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.data.snapshot.GlobalSnapshotTrackChangeRepository
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.database.entity.SnapshotTimestampCount
import com.absinthe.libchecker.database.entity.TrackItem
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.comparison.model.ComparisonDashboardLabels
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonLists
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonSide
import com.absinthe.libchecker.domain.snapshot.comparison.presentation.SnapshotComparisonViewModel.ComparisonResult
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotDiffsUseCase
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDiffCache
import com.absinthe.libchecker.domain.snapshot.track.presentation.TrackWorkflow
import com.absinthe.libchecker.domain.snapshot.track.usecase.CompareTrackedSnapshotListsUseCase
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

class SnapshotComparisonViewModelInstrumentedTest {
  @Test
  fun resolvesCacheOffMainOnlyForArchives() = runBlocking {
    val koin = GlobalContext.get()
    var requests = 0
    val workflow = SnapshotComparisonWorkflow(koin.get(), koin.get()) {
      assertFalse(Looper.getMainLooper().isCurrentThread)
      requests++
      throw CacheRequested()
    }
    val model = SnapshotComparisonViewModel(koin.get(), koin.get(), koin.get(), workflow)
    try {
      withTimeout(5000) {
        withContext(Dispatchers.Main) {
          model.selectSnapshot(SnapshotComparisonSide.LEFT, 1L)
          model.selectSnapshot(SnapshotComparisonSide.RIGHT, 1L)
          model.compare(48)
        }
        model.comparison.first { it is ComparisonResult.Failed }
        assertEquals(0, requests)
        withContext(Dispatchers.Main) {
          model.selectArchive(SnapshotComparisonSide.RIGHT, Uri.parse("content://test/app.apk"))
          model.compare(48)
        }
        model.comparison.first { it is ComparisonResult.Failed }
        assertEquals(1, requests)
      }
    } finally {
      withContext(Dispatchers.Main) { model.selectSnapshot(SnapshotComparisonSide.LEFT, 2) }
    }
  }

  @Test
  fun dashboardIgnoresFallbackCountsAndComparisonSurvivesLateCollection() = runBlocking {
    val koin = GlobalContext.get()
    val blocked = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    val repository = object : SnapshotRepository by koin.get<SnapshotRepository>() {
      override fun observeTarget(requested: Long) = flowOf(SnapshotTimestampCount(2, 17))
      override suspend fun getTrackItems() = emptyList<com.absinthe.libchecker.database.entity.TrackItem>()
      override suspend fun getComparisonCandidates(oldTimestamp: Long, newTimestamp: Long, onlyPackage: String?): SnapshotComparisonLists {
        if (oldTimestamp == 1L || newTimestamp == 1L) {
          blocked.complete(Unit)
          release.await()
        }
        return SnapshotComparisonLists(emptyList(), emptyList())
      }
    }
    val compare = CompareSnapshotDiffsUseCase(repository, CompareTrackedSnapshotListsUseCase(repository, koin.get()), koin.get())
    val model = SnapshotComparisonViewModel(compare, repository, koin.get(), koin.get())
    withTimeout(5000) {
      withContext(Dispatchers.Main) {
        assertTrue(model.acceptInitialIntent())
        assertFalse(model.acceptInitialIntent())
        model.selectSnapshot(SnapshotComparisonSide.LEFT, 1)
        model.selectSnapshot(SnapshotComparisonSide.RIGHT, 2)
        val labels = ComparisonDashboardLabels("Time", "Select", "Apps", "0")
        val dashboard = model.dashboard(labels).first { it.right.appsCountText == "17" }
        assertEquals("0", dashboard.left.appsCountText)
        model.compare(48)
        blocked.await()
        model.selectSnapshot(SnapshotComparisonSide.LEFT, 3)
        assertSame(ComparisonResult.Idle, model.comparison.value)
        model.compare(48)
        release.complete(Unit)
        val rows = model.comparison.first { it is ComparisonResult.Rows } as ComparisonResult.Rows
        assertTrue(rows.items.isEmpty())
        assertSame(rows, model.comparison.first())
        model.selectSnapshot(SnapshotComparisonSide.LEFT, 2)
        model.compare(48)
        val failure = model.comparison.first { it is ComparisonResult.Failed }
        model.dismiss(failure)
        assertSame(ComparisonResult.Idle, model.comparison.value)
      }
    }
  }

  @Test
  fun trackingCanChangeDuringDiffAndDisplayedRowsFollowSubsequentWrites() = runBlocking {
    val koin = GlobalContext.get()
    val computing = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    val tracked = mutableSetOf<TrackItem>()
    var deleted = false
    val repository = object : SnapshotRepository by koin.get<SnapshotRepository>() {
      override suspend fun getTrackItems() = tracked.toList()
      override suspend fun insertTrackItem(item: TrackItem) {
        tracked.add(item)
      }
      override suspend fun deleteTrackItem(item: TrackItem) {
        tracked.remove(item)
      }
      override suspend fun deleteSnapshotDiff(packageName: String) = Unit
      override suspend fun getComparisonCandidates(oldTimestamp: Long, newTimestamp: Long, onlyPackage: String?): SnapshotComparisonLists? {
        if (deleted) return null
        val previous = object : AbstractList<SnapshotItem>() {
          override val size = 1
          override fun get(index: Int): SnapshotItem {
            computing.complete(Unit)
            check(release.await(10, TimeUnit.SECONDS))
            return item(oldTimestamp)
          }
        }
        return SnapshotComparisonLists(previous, listOf(item(newTimestamp).copy(packageName = "another.app")))
      }
    }
    val workflow = TrackWorkflow(
      InstrumentationRegistry.getInstrumentation().targetContext.packageManager,
      koin.get(),
      repository,
      GlobalSnapshotTrackChangeRepository()
    )
    val compare = CompareSnapshotDiffsUseCase(repository, CompareTrackedSnapshotListsUseCase(repository, koin.get()), koin.get())
    val model = SnapshotComparisonViewModel(compare, repository, koin.get(), koin.get())
    suspend fun awaitTracking(expected: Boolean) {
      model.comparison.first { result ->
        result is ComparisonResult.Rows && result.items.single { it.packageName == "example.app" }.isTrackItem == expected
      }
    }
    try {
      withTimeout(5000) {
        withContext(Dispatchers.Main) {
          model.selectSnapshot(SnapshotComparisonSide.LEFT, 1)
          model.selectSnapshot(SnapshotComparisonSide.RIGHT, 2)
          model.compare(48)
        }
        computing.await()
        workflow.setPackageTracked("example.app", true)
        release.countDown()
        awaitTracking(true)
        workflow.setPackageTracked("example.app", false)
        awaitTracking(false)
        SnapshotDiffCache.mutateInputs { deleted = true }
        model.comparison.first { it is ComparisonResult.Failed }
        Unit
      }
    } finally {
      release.countDown()
      withContext(Dispatchers.Main) { model.selectSnapshot(SnapshotComparisonSide.LEFT, 3) }
    }
  }

  @Test
  fun retriedComparisonCanRecoverDetailsFromTheWinningRevisionOnly() = runBlocking {
    val koin = GlobalContext.get()
    val computing = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    var replaced = false
    var exactReads = 0
    val repository = object : SnapshotRepository by koin.get<SnapshotRepository>() {
      override suspend fun getTrackItems() = emptyList<TrackItem>()
      override suspend fun getComparisonCandidates(oldTimestamp: Long, newTimestamp: Long, onlyPackage: String?): SnapshotComparisonLists {
        val previous = when {
          !replaced -> object : AbstractList<SnapshotItem>() {
            override val size = 1
            override fun get(index: Int): SnapshotItem {
              computing.complete(Unit)
              check(release.await(10, TimeUnit.SECONDS))
              return item(oldTimestamp)
            }
          }

          onlyPackage == null -> listOf(item(oldTimestamp).copy(label = "Replacement", services = ""))

          else -> {
            exactReads++
            listOf(item(oldTimestamp).copy(label = "Replacement", services = "[\"example.Service\"]"))
          }
        }
        return SnapshotComparisonLists(previous, listOf(item(newTimestamp).copy(versionCode = 2)))
      }
    }
    val compare = CompareSnapshotDiffsUseCase(repository, CompareTrackedSnapshotListsUseCase(repository, koin.get()), koin.get())
    val pending = async(Dispatchers.IO) { requireNotNull(compare(1, 2) {}).single() }
    try {
      withTimeout(5000) { computing.await() }
      SnapshotDiffCache.mutateInputs { replaced = true }
    } finally {
      release.countDown()
    }
    val row = pending.await()
    assertEquals("Replacement", row.labelDiff.old)
    assertTrue(row.comparisonIncomplete)
    val recovered = compare.forDetail(row)
    assertFalse(recovered.comparisonIncomplete)
    assertEquals(1, recovered.removed)
    SnapshotDiffCache.mutateInputs { replaced = false }
    assertSame(row, compare.forDetail(row))
    assertEquals(1, exactReads)
  }

  @Test
  fun mixedComparisonRefreshesHistoryAndTrackingWithoutReopeningArchive() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val koin = GlobalContext.get()
    var history: SnapshotItem? = item(1).copy(packageName = context.packageName)
    var tracked = false
    var preparations = 0
    val repository = object : SnapshotRepository by koin.get<SnapshotRepository>() {
      override suspend fun getSnapshot(timestamp: Long, packageName: String) = history?.takeIf { it.timeStamp == timestamp && it.packageName == packageName }

      override suspend fun getTrackItems() = if (tracked) listOf(TrackItem(context.packageName)) else emptyList()
    }
    val workflow = SnapshotComparisonWorkflow(repository, koin.get()) {
      preparations++
      context.cacheDir
    }
    val compare = CompareSnapshotDiffsUseCase(repository, CompareTrackedSnapshotListsUseCase(repository, koin.get()), koin.get())
    val model = SnapshotComparisonViewModel(compare, repository, koin.get(), workflow)
    suspend fun awaitRow(label: String, expectedTracking: Boolean) {
      model.comparison.first { result ->
        result is ComparisonResult.Rows && result.items.singleOrNull()?.let {
          it.labelDiff.old == label && it.isTrackItem == expectedTracking
        } == true
      }
    }
    try {
      withContext(Dispatchers.Main) {
        model.selectSnapshot(SnapshotComparisonSide.LEFT, 1)
        model.selectArchive(SnapshotComparisonSide.RIGHT, Uri.fromFile(File(context.applicationInfo.sourceDir)))
        model.compare(48)
      }
      withTimeout(30000) { awaitRow("Example", false) }
      withTimeout(5000) {
        SnapshotDiffCache.mutateInputs { history = checkNotNull(history).copy(label = "Replacement") }
        awaitRow("Replacement", false)
        SnapshotDiffCache.mutateInputs { tracked = true }
        awaitRow("Replacement", true)
        SnapshotDiffCache.mutateInputs { history = null }
        model.comparison.first { it is ComparisonResult.Failed }
      }
      assertEquals(1, preparations)
    } finally {
      withContext(Dispatchers.Main) { model.selectSnapshot(SnapshotComparisonSide.LEFT, 2) }
    }
  }

  private fun item(timestamp: Long) = SnapshotItem(
    id = null, packageName = "example.app", timeStamp = timestamp, label = "Example",
    versionName = "1", versionCode = 1, isArchived = false, installedTime = 1, lastUpdatedTime = 1,
    isSystem = false, abi = 0, targetApi = 30, nativeLibs = "[]", services = "[]", activities = "[]",
    receivers = "[]", providers = "[]", permissions = "[]", metadata = "[]", packageSize = 1,
    compileSdk = 30, minSdk = 26
  )

  private class CacheRequested : RuntimeException()
}
