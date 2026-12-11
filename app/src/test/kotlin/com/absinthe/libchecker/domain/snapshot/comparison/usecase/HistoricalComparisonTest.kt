package com.absinthe.libchecker.domain.snapshot.comparison.usecase

import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonLists
import com.absinthe.libchecker.domain.snapshot.list.capture.SnapshotCaptureBaseline
import com.absinthe.libchecker.domain.snapshot.track.usecase.CompareTrackedSnapshotListsUseCase
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HistoricalComparisonTest {
  @get:Rule val folder = TemporaryFolder()

  @Test
  fun restoreAtSameTimestampFinishesDuringDiffAndReplacesObsoleteRows() = runBlocking {
    val computing = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    // The first element is consumed when the diff builds its index, after all repository reads.
    var previous: List<SnapshotItem> = object : AbstractList<SnapshotItem>() {
      override val size = 1
      override fun get(index: Int): SnapshotItem {
        computing.complete(Unit)
        check(release.await(10, TimeUnit.SECONDS))
        return item("obsolete", 1)
      }
    }
    val repository = Proxy.newProxyInstance(
      SnapshotRepository::class.java.classLoader,
      arrayOf(SnapshotRepository::class.java)
    ) { _, method, _ ->
      when (method.name) {
        "getComparisonCandidates" -> SnapshotComparisonLists(previous, listOf(item("current", 2)))
        "getTrackItems" -> emptyList<Any>()
        else -> error(method.name)
      }
    } as SnapshotRepository
    val compare = CompareTrackedSnapshotListsUseCase(repository, CompareSnapshotListsUseCase(CompareSnapshotItemsUseCase()))
    val result = async(Dispatchers.Default) { compare.byTimestamp(1, 2) }
    try {
      withTimeout(5000) {
        computing.await()
        SnapshotCaptureBaseline(folder.newFile()).restore {
          previous = listOf(item("replacement", 1))
        }
      }
    } finally {
      release.countDown()
    }
    assertEquals(setOf("replacement", "current"), result.await()!!.map { it.packageName }.toSet())
  }

  private fun item(name: String, timestamp: Long) = SnapshotItem(
    id = null, packageName = name, timeStamp = timestamp, label = name, versionName = "1",
    versionCode = 1, isArchived = false, installedTime = 1, lastUpdatedTime = 1,
    isSystem = false, abi = 0, targetApi = 30, nativeLibs = "[]", services = "[]", activities = "[]",
    receivers = "[]", providers = "[]", permissions = "[]", metadata = "[]", packageSize = 1,
    compileSdk = 30, minSdk = 26
  )
}
