package com.absinthe.libchecker.database

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteBlobTooBigException
import android.os.SystemClock
import androidx.lifecycle.SavedStateHandle
import androidx.room3.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.data.snapshot.LocalSnapshotRepository
import com.absinthe.libchecker.data.snapshot.ProtoSnapshotArchiveCodec
import com.absinthe.libchecker.database.entity.SnapshotDiffStoringItem
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.database.entity.TrackItem
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotItemFactory
import com.absinthe.libchecker.domain.snapshot.SnapshotRead
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonLists
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotContributionUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotDiffsUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotItemsUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotListsUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotWithInstalledAppsUseCase
import com.absinthe.libchecker.domain.snapshot.detail.repository.SnapshotDetailPayloadRepository
import com.absinthe.libchecker.domain.snapshot.detail.ui.saveSnapshotDetail
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDiffCache
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotWrites
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotUpdatedAppItem
import com.absinthe.libchecker.domain.snapshot.timenode.presentation.TimeNodeViewModel
import com.absinthe.libchecker.domain.snapshot.track.usecase.CompareTrackedSnapshotListsUseCase
import com.absinthe.libchecker.utils.JsonUtil
import com.absinthe.libchecker.utils.extensions.getPackageSize
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class HistoricalSnapshotComparisonInstrumentedTest {
  private val compareLists = CompareSnapshotListsUseCase(CompareSnapshotItemsUseCase())

  @Test
  fun liveComparisonReadsOnlyCandidateRowsAndCacheBodies() = withRoom { database ->
    val dao = database.lcDao()
    val packages = 2_000
    val size = installedSize()
    val activities = (1..24).joinToString(prefix = "[", postfix = "]") { "\"example.Component$it\"" }
    val baseline = (0 until packages).map { row("test.app$it", 1).copy(packageSize = size, activities = activities) }
    dao.insertSnapshots(baseline)
    // Even a populated, unrelated cache must not force every JSON body into memory.
    val compareItems = CompareSnapshotItemsUseCase()
    val cache = baseline.associate { item ->
      val diff = requireNotNull(compareItems(item, item.copy(versionCode = 2), emptySet()))
      item.packageName to SnapshotDiffStoringItem(item.packageName, 1, false, requireNotNull(JsonUtil.toJson(diff)), "stale")
    }
    dao.insertSnapshotDiffs(cache.values.toList())
    val allRows = dao.getSnapshots(1)
    assertEquals(packages, allRows.size)
    for (changed in listOf(0, 20, 200, 500, 1000, 1500, packages)) {
      val current = baseline.mapIndexed { index, item ->
        if (index < changed) item.copy(versionCode = 2, services = "[\"new\"]") else item
      }.associateBy { it.packageName }
      val counted = CountingDao(dao)
      val expected = allRows.mapNotNull { previous ->
        val installed = current.getValue(previous.packageName)
        if (previous.versionCode == installed.versionCode) null else compareItems(previous, installed, emptySet())
      }
      val rows = compareLive(counted, current)
      assertEquals(changed, rows.size)
      assertEquals(expected, rows)
      assertEquals(changed, counted.fullRows)
      assertEquals(changed, counted.cacheRows)
      measureLiveRoomReads(database, allRows, cache, expected.map { it.packageName })
    }
  }

  // Isolate Room input materialization from the synthetic inventory and APK reads.
  // Both paths know the same candidate names. Include the key projection, filtering
  // in the optimized time, but not assertions or logging.
  private suspend fun measureLiveRoomReads(
    database: LCDatabase,
    allRows: List<SnapshotItem>,
    cache: Map<String, SnapshotDiffStoringItem>,
    names: List<String>
  ) {
    val candidates = names.toSet()
    val candidateRows = allRows.filter { it.packageName in candidates }
    val candidateCache = cache.filterKeys { it in candidates }
    suspend fun sample(optimized: Boolean, pair: Int) {
      val counted = CountingDao(database.lcDao())
      val repository = LocalSnapshotRepository(counted)
      val start = SystemClock.elapsedRealtimeNanos()
      val rows = if (optimized) {
        val keys = requireNotNull(repository.getComparisonKeys(1))
        repository.getComparisonDetails(1, keys.filterKeys { it in candidates }, keys.size)
      } else {
        repository.getSnapshots(1)
      }
      val bodies = if (optimized) repository.getSnapshotDiffs(names) else counted.getAllSnapshotDiffs()
      val wallUs = (SystemClock.elapsedRealtimeNanos() - start) / 1_000
      assertEquals(if (optimized) candidateRows else allRows, rows)
      assertEquals(if (optimized) candidateCache else cache, bodies.associateBy { it.packageName })
      assertEquals(rows.size, counted.fullRows)
      assertEquals(rows.size, bodies.size)
      if (pair == 0) return
      val path = if (optimized) "optimized" else "baseline"
      val line = "LCBench scenario=live_snapshot_room packages=${allRows.size} changed=${names.size} pair=$pair path=$path " +
        "wallUs=$wallUs fullRows=${counted.fullRows} cacheRows=${bodies.size}"
      InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply { putString("stream", "$line\n") })
    }
    sample(false, 0)
    sample(true, 0)
    for (pair in 1..6) {
      sample(pair % 2 == 0, pair)
      sample(pair % 2 != 0, pair)
    }
  }

  @Test
  fun liveComparisonPreservesWideFallbackLastDuplicateTrackingAndOrder() = withDatabase { dao ->
    val size = installedSize()
    fun app(name: String) = row(name, 1).copy(packageSize = size)
    dao.insertSnapshots(
      listOf(
        app("removed"),
        app("duplicate"),
        app("duplicate").copy(versionCode = 3),
        app("archived").copy(isArchived = true),
        app("resized").copy(packageSize = size + 1),
        app("updated").copy(lastUpdatedTime = 0),
        app("tracked"),
        app("stable").copy(services = "[\"" + "s".repeat(96 * 1024) + "\"]")
      )
    )
    dao.insert(TrackItem("tracked"))
    val current = listOf("updated", "new.z", "tracked", "stable", "resized", "new.a", "duplicate", "archived")
      .associateWith(::app)
    val wideId = dao.getComparisonKeys(1).single { it.packageName == "stable" }.id
    for (failWindow in listOf(false, true)) {
      val window = object : LCDao by dao {
        override suspend fun getSnapshots(timestamp: Long): List<SnapshotItem> {
          if (failWindow) throw SQLiteBlobTooBigException()
          return dao.getSnapshots(timestamp)
        }

        override suspend fun getSnapshotsByIds(ids: List<Long>): List<SnapshotItem> {
          if (failWindow && wideId in ids) throw SQLiteBlobTooBigException()
          return dao.getSnapshotsByIds(ids)
        }
      }
      val original = LocalSnapshotRepository(window).getSnapshots(1).associateBy { it.packageName }
      val compareItems = CompareSnapshotItemsUseCase()
      val expected = listOf("removed", "new.z", "new.a", "archived", "duplicate", "resized", "tracked", "updated")
        .map { compareItems(original[it], current[it], setOf("tracked")) }
      val rows = compareLive(window, current)
      assertEquals(expected, rows)
      assertEquals(3L, rows.single { it.packageName == "duplicate" }.versionCodeDiff.old)
    }
  }

  private fun installedSize() = PackageInfo().apply {
    applicationInfo = InstrumentationRegistry.getInstrumentation().targetContext.applicationInfo
  }.getPackageSize(true)

  private suspend fun compareLive(dao: LCDao, current: Map<String, SnapshotItem>, onlyPackage: String? = null): List<SnapshotDiffItem> {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val inventory = object : InstalledAppRepository by GlobalContext.get().get<InstalledAppRepository>() {
      private fun info(item: SnapshotItem) = PackageInfo().apply {
        packageName = item.packageName
        applicationInfo = context.applicationInfo
        @Suppress("DEPRECATION")
        versionCode = item.versionCode.toInt()
        lastUpdateTime = item.lastUpdatedTime
      }

      override fun getFreshApplication(packageName: String) = current[packageName]?.let(::info)

      override fun getApplicationMap(forceUpdate: Boolean): Map<String, PackageInfo> {
        check(onlyPackage == null) { "Unexpected full inventory" }
        return current.mapValues { info(it.value) }
      }
    }
    val factory = object : SnapshotItemFactory {
      override fun create(packageManager: PackageManager, packageInfo: PackageInfo) = SnapshotRead(current.getValue(packageInfo.packageName))
    }
    val repository = LocalSnapshotRepository(dao)
    val live = CompareSnapshotWithInstalledAppsUseCase(context.packageManager, inventory, factory, CompareSnapshotItemsUseCase(), ProtoSnapshotArchiveCodec()) { byteArrayOf() }
    val compare = CompareSnapshotDiffsUseCase(repository, CompareTrackedSnapshotListsUseCase(repository, compareLists), live)
    return requireNotNull(compare(1, onlyPackage = onlyPackage) {})
  }

  @Test
  fun comparesTwoThousandPackagesAtThreeChangeDensities() = withDatabase { dao ->
    val counted = CountingDao(dao)
    val repository = LocalSnapshotRepository(counted)
    val compare = CompareTrackedSnapshotListsUseCase(repository, compareLists)
    val packages = 2_000
    val components = (1..24).joinToString(prefix = "[", postfix = "]") { "\"example.Component$it\"" }
    suspend fun insert(timestamp: Long, changed: Int) {
      (0 until packages).chunked(100).forEach { batch ->
        dao.insertSnapshots(
          batch.map { i ->
            row("test.app$i", timestamp, if (i < changed) 2 else 1).copy(activities = components)
          }
        )
      }
    }
    insert(1, 0)
    dao.insert(TrackItem("test.app0"))

    for (changed in listOf(0, 20, packages)) {
      val time = 2L + changed
      insert(time, changed)
      suspend fun original() = compare(repository.getSnapshots(1), repository.getSnapshots(time))
      suspend fun optimized() = compare.byTimestamp(1, time)

      // Compare every field and its position. Also warm both paths before sampling either.
      val expectedNames = (0 until changed).map { "test.app$it" }.sorted()
      assertEquals(expectedNames, requireNotNull(original()).map { it.packageName })
      assertEquals(original(), optimized())
      // Reverse order on the second pair to reduce order bias. Outputs from one sample
      // must be released before measuring the other path's heap.
      for (path in listOf("original", "optimized", "optimized", "original")) {
        counted.fullRows = 0
        measure(path, changed, counted) {
          val result = if (path == "original") original() else optimized()
          assertEquals(changed, requireNotNull(result).size)
        }
        assertEquals(if (path == "original") 2 * packages else 2 * changed, counted.fullRows)
      }
      dao.deleteSnapshots(time)
    }
  }

  @Test
  fun preservesOrderingLastDuplicateTrackingAndMissingSide() = withDatabase { dao ->
    val repository = LocalSnapshotRepository(dao)
    val compare = CompareTrackedSnapshotListsUseCase(repository, compareLists)
    dao.insertSnapshots(
      listOf(
        row("removed", 1),
        row("changed", 1),
        row("changed", 1, 3),
        row("stable", 1),
        row("added", 2),
        row("stable", 2),
        row("changed", 2, 2),
        row("changed", 2, 4)
      )
    )
    dao.insert(TrackItem("changed"))
    val rows = requireNotNull(compare.byTimestamp(1, 2))
    assertEquals(compare(repository.getSnapshots(1), repository.getSnapshots(2)), rows)
    assertEquals(listOf("removed", "added", "changed"), rows.map { it.packageName })
    assertTrue(rows[0].deleted && rows[1].newInstalled && rows[2].isTrackItem)
    assertEquals(SnapshotDiffItem.DiffNode(3L, 4L), rows[2].versionCodeDiff)
    assertNull(compare.byTimestamp(1, 3))
    assertNull(compare.byTimestamp(3, 2))

    dao.insertSnapshots(listOf(row("stable", 3), row("stable", 4), row("only.addition", 4)))
    assertTrue(requireNotNull(compare.byTimestamp(3, 4)).single().newInstalled)
    assertTrue(requireNotNull(compare.byTimestamp(4, 3)).single().deleted)
  }

  @Test
  fun exactComparisonsReadOnlyTheWinningRowsAndPreserveMissingSides() = withDatabase { dao ->
    dao.insertSnapshots(
      listOf(
        row("absent.now", 1),
        row("target", 1, 1),
        row("target", 1, 2),
        row("target", 2, 3),
        row("target", 2, 4),
        row("added", 2)
      )
    )
    dao.insert(TrackItem("target"))
    val exact = object : LCDao by dao {
      override suspend fun getComparisonKeys(timestamp: Long) = error("Unexpected full baseline")
      override suspend fun getSnapshots(timestamp: Long) = error("Unexpected full payload")
      override suspend fun getTrackItems() = error("Unexpected full tracking list")
    }
    val repository = LocalSnapshotRepository(exact)
    val compare = CompareTrackedSnapshotListsUseCase(repository, compareLists)
    val live = listOf(row("target", 2, 4), row("added", 2)).associateBy { it.packageName }
    for (name in listOf("target", "absent.now", "added", "missing")) {
      val historical = requireNotNull(compare.byTimestamp(1, 2, name))
      val current = compareLive(exact, live, name)
      assertEquals(historical, current)
      when (name) {
        "target" -> {
          assertTrue(historical.single().isTrackItem)
          assertEquals(SnapshotDiffItem.DiffNode(2L, 4L), historical.single().versionCodeDiff)
        }

        "absent.now" -> assertTrue(historical.single().deleted)

        "added" -> assertTrue(historical.single().newInstalled)

        "missing" -> assertTrue(historical.isEmpty())
      }
    }
    assertNull(compare.byTimestamp(1, 3, "target"))
    dao.deleteSnapshots(1)
    assertTrue(compareLive(exact, live, "added").isEmpty())
  }

  @Test
  fun oversizedCandidateAndUnchangedSiblingPreserveHealthyDetails() = withDatabase { dao ->
    val hugeServices = "[\"" + "s".repeat(4 * 1024 * 1024) + "\"]"
    for (wideChanged in listOf(false, true)) {
      val oldTime = if (wideChanged) 3L else 1L
      val newTime = oldTime + 1
      dao.insertSnapshots(
        listOf(
          row("large", oldTime).copy(services = hugeServices),
          row("large", newTime, if (wideChanged) 2 else 1),
          row("small", oldTime).copy(services = "[\"old\"]"),
          row("small", newTime, 2).copy(services = "[\"new\"]"),
          row("unchanged", oldTime),
          row("unchanged", newTime)
        )
      )
      // Exercise the actual platform first. Room drivers differ in whether a large
      // SQLite value passes through CursorWindow, so enforce the failing path too.
      val hugeId = dao.getComparisonKeys(oldTime).single { it.packageName == "large" }.id
      for (forceWindowFailure in listOf(false, true)) {
        val windowDao = object : LCDao by dao {
          override suspend fun getSnapshots(timestamp: Long): List<SnapshotItem> {
            if (forceWindowFailure && timestamp == oldTime) throw SQLiteBlobTooBigException()
            return dao.getSnapshots(timestamp)
          }

          override suspend fun getSnapshotsByIds(ids: List<Long>): List<SnapshotItem> {
            if (forceWindowFailure && hugeId in ids) throw SQLiteBlobTooBigException()
            return dao.getSnapshotsByIds(ids)
          }
        }
        val repository = LocalSnapshotRepository(windowDao)
        val compare = CompareTrackedSnapshotListsUseCase(repository, compareLists)
        val actual = requireNotNull(compare.byTimestamp(oldTime, newTime))
        val sibling = actual.single { it.packageName == "small" }
        assertEquals(SnapshotDiffItem.DiffNode("[\"old\"]", "[\"new\"]"), sibling.servicesDiff)
        assertEquals(1, sibling.removed)
        assertEquals(1, sibling.added)
        assertEquals(listOf(sibling), compare.byTimestamp(oldTime, newTime, "small"))
        val reverse = requireNotNull(compare.byTimestamp(newTime, oldTime))
        assertEquals(SnapshotDiffItem.DiffNode("[\"new\"]", "[\"old\"]"), reverse.single { it.packageName == "small" }.servicesDiff)
        if (wideChanged) {
          assertEquals(1, actual.single { it.packageName == "large" }.removed)
          assertEquals(1, reverse.single { it.packageName == "large" }.added)
        }
      }
    }
  }

  @Test
  fun partialChunkFailureIsLocalToOneFieldAndExactQueriesSkipOtherPackages() = withDatabase { dao ->
    val size = installedSize()
    val payload = "[\"" + "📦数据".repeat(32_768) + "\"]"
    val wide = row("wide", 1).copy(packageSize = size, services = payload, permissions = "[\"camera\"]")
    val healthy = row("healthy", 1).copy(packageSize = size, services = "[\"old\"]")
    val stable = row("stable", 1).copy(packageSize = size, services = payload)
    val current = listOf(
      row("healthy", 2, 2).copy(packageSize = size),
      row("wide", 2, 2).copy(packageSize = size, services = "[\"new\"]"),
      stable.copy(timeStamp = 2)
    ).associateBy { it.packageName }
    dao.insertSnapshots(listOf(healthy, stable, wide) + current.values)
    val ids = dao.getComparisonKeys(1).associate { it.packageName to it.id }
    val wideId = ids.getValue("wide")
    var failChunk = true
    var failHeader = false
    val selected = mutableSetOf<Long>()
    var chunks = 0
    val window = object : LCDao by dao {
      override suspend fun getSnapshots(timestamp: Long): List<SnapshotItem> = error("Unexpected full read")

      override suspend fun getSnapshotsByIds(ids: List<Long>): List<SnapshotItem> {
        selected.addAll(ids)
        if (wideId in ids) throw SQLiteBlobTooBigException()
        return dao.getSnapshotsByIds(ids)
      }

      override suspend fun getSnapshotTextChunk(id: Long, field: String, start: Int, count: Int, remaining: Int): String? {
        assertEquals(wideId, id)
        chunks++
        if (failHeader && field == "label") throw SQLiteBlobTooBigException()
        if (failChunk && field == "services" && start > 1) throw SQLiteBlobTooBigException()
        return dao.getSnapshotTextChunk(id, field, start, count, remaining)
      }
    }
    val repository = LocalSnapshotRepository(window)
    val compare = CompareTrackedSnapshotListsUseCase(repository, compareLists)
    val historical = requireNotNull(compare.byTimestamp(1, 2))
    assertEquals(listOf("healthy", "wide"), historical.map { it.packageName })
    assertEquals(historical, compareLive(window, current))
    assertTrue(ids.getValue("stable") !in selected)
    val normal = historical.first()
    assertTrue(!normal.comparisonIncomplete && normal.removed == 1)
    val partial = historical.last()
    assertTrue(partial.comparisonIncomplete && !partial.activitiesIncomplete)
    assertEquals(0, partial.added)
    assertEquals(1, partial.removed)
    val reverse = requireNotNull(compare.byTimestamp(2, 1, "wide")).single()
    assertTrue(reverse.comparisonIncomplete)
    assertEquals(1, reverse.added)
    assertEquals(0, reverse.removed)

    selected.clear()
    chunks = 0
    assertEquals(listOf(normal), compareLive(window, current, "healthy"))
    assertEquals(setOf(ids.getValue("healthy")), selected)
    assertEquals(0, chunks)
    failChunk = false
    val recovered = compareLive(window, current, "wide").single()
    assertTrue(chunks > 1)
    assertEquals(payload, recovered.servicesDiff.old)
    assertTrue(!recovered.comparisonIncomplete)
    assertEquals(1, recovered.added)
    assertEquals(2, recovered.removed)
    assertNull(dao.getSnapshotTextChunk(wideId, "services", 1, 32, remaining = 1_024))
    failHeader = true
    val summary = compareLive(window, current, "wide").single()
    assertTrue(summary.comparisonIncomplete)
    assertEquals(1L, summary.versionCodeDiff.old)
    assertEquals(0, summary.added + summary.removed)
  }

  @Test
  fun wideRowsShareOneComparisonBudgetAndRetryOnlyOnTheOriginalRevision() = withDatabase { dao ->
    // Force the same CursorWindow boundary on every Room driver. The artificial
    // service columns alone would consume 1.5x the allowance across both sides.
    val budgetBytes = minOf(Runtime.getRuntime().maxMemory() / 8, 32L * 1024 * 1024)
    val width = (budgetBytes / 32).toInt()
    val before = "[\"" + "a".repeat(width) + "\"]"
    val after = "[\"" + "b".repeat(width) + "\"]"
    val names = (0 until 12).map { "wide.$it" }
    val timestamps = mutableMapOf<Long, Long>()
    for (time in 1L..2L) {
      dao.insertSnapshots(names.map { row(it, time, time) } + row("z.normal", time, time).copy(services = "[\"name$time\"]"))
      dao.getComparisonKeys(time).filter { it.packageName in names }.forEach { timestamps[it.id] = time }
    }
    var chunks = 0
    val window = object : LCDao by dao {
      override suspend fun getSnapshots(timestamp: Long): List<SnapshotItem> = throw SQLiteBlobTooBigException()

      override suspend fun getSnapshotsByIds(ids: List<Long>): List<SnapshotItem> {
        if (ids.any { it in timestamps }) throw SQLiteBlobTooBigException()
        return dao.getSnapshotsByIds(ids)
      }

      override suspend fun getSnapshotTextChunk(id: Long, field: String, start: Int, count: Int, remaining: Int): String? {
        chunks++
        if (field != "services") return dao.getSnapshotTextChunk(id, field, start, count, remaining)
        val json = if (timestamps.getValue(id) == 1L) before else after
        if (json.length > remaining) return null
        return json.substring(start - 1, minOf(start - 1 + count, json.length))
      }
    }
    val repository = LocalSnapshotRepository(window)
    val compare = CompareSnapshotDiffsUseCase(repository, CompareTrackedSnapshotListsUseCase(repository, compareLists), GlobalContext.get().get())
    val rows = requireNotNull(compare(1, 2) {})
    val wide = rows.filter { it.packageName in names }
    assertEquals(names.size, wide.size)
    val recoveredBytes = wide.sumOf { (it.servicesDiff.old.length + it.servicesDiff.new.orEmpty().length) * 2L }
    assertTrue("Recovered $recoveredBytes, budget $budgetBytes", recoveredBytes in 1..budgetBytes)
    InstrumentationRegistry.getInstrumentation().sendStatus(
      0,
      android.os.Bundle().apply {
        val requested = names.size * (before.length + after.length) * 2L
        putString("stream", "Recovery UTF16 bytes: requested=$requested retained=$recoveredBytes limit=$budgetBytes incomplete=${wide.count { it.comparisonIncomplete }}\n")
      }
    )
    val normal = rows.single { it.packageName == "z.normal" }
    assertTrue(!normal.comparisonIncomplete && normal.added == 1 && normal.removed == 1)
    val partial = wide.first { it.comparisonIncomplete }
    assertEquals(0, partial.added + partial.removed + partial.changed + partial.moved)
    val resolved = compare.forDetail(partial)
    assertTrue(!resolved.comparisonIncomplete && resolved.added == 1 && resolved.removed == 1)
    assertEquals(before, resolved.servicesDiff.old)
    assertEquals(after, resolved.servicesDiff.new)
    SnapshotWrites.mutate {
      SnapshotDiffCache.mutateInputs {
        val original = requireNotNull(dao.getSnapshot(1, partial.packageName))
        dao.update(original.copy(label = "replacement"))
      }
    }
    val priorReads = chunks
    assertSame(partial, compare.forDetail(partial))
    assertEquals(priorReads, chunks)
  }

  @Test
  fun oversizedRecoveredDetailStillOpensTheOriginalPartialRow() = withDatabase { dao ->
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val koin = GlobalContext.get()
    val original = koin.get<CompareSnapshotDiffsUseCase>()
    val store = koin.get<SnapshotDetailPayloadRepository>()
    val base = LocalSnapshotRepository(dao)
    // Both sides together fit the UTF-16 recovery budget, but not the UTF-8 navigation cache.
    val services = "[\"" + "汉".repeat(6 * 1024 * 1024) + "\"]"
    var exactReads = 0
    val repository = object : SnapshotRepository by base {
      override suspend fun getComparisonCandidates(oldTimestamp: Long, newTimestamp: Long, onlyPackage: String?): SnapshotComparisonLists {
        val payload = if (onlyPackage == null) "" else services.also { exactReads++ }
        return SnapshotComparisonLists(
          listOf(row("wide", oldTimestamp).copy(services = payload)),
          listOf(row("wide", newTimestamp, 2).copy(services = payload, permissions = "[\"camera\"]"))
        )
      }
    }
    val compare = CompareSnapshotDiffsUseCase(repository, CompareTrackedSnapshotListsUseCase(repository, compareLists), koin.get())
    try {
      koin.declare(compare)
      val partial = requireNotNull(compare(1, 2) {}).single()
      assertTrue(partial.comparisonIncomplete)
      assertEquals(1, partial.added)
      val id = context.saveSnapshotDetail(partial)
      assertEquals(1, exactReads)
      assertEquals(partial, store.load(id))
      assertTrue(id.isNotBlank())
    } finally {
      koin.declare(original)
    }
  }

  @Test
  fun timeNodeWideChunksAndBothSidesCannotStraddleAReplacement() = withDatabase { dao ->
    val name = "example"
    val old = "[\"" + "a".repeat(96 * 1024) + "\"]"
    val replacement = "[\"" + "b".repeat(96 * 1024) + "\"]"
    dao.insertSnapshots(listOf(row(name, 1).copy(services = old), row(name, 2, 2)))
    val firstChunk = CompletableDeferred<Unit>()
    val writerWaiting = CompletableDeferred<Unit>()
    val window = object : LCDao by dao {
      override suspend fun getSnapshot(timestamp: Long, packageName: String): SnapshotItem? = throw SQLiteBlobTooBigException()

      override suspend fun getSnapshotTextChunk(id: Long, field: String, start: Int, count: Int, remaining: Int): String? {
        val part = dao.getSnapshotTextChunk(id, field, start, count, remaining)
        if (field == "services" && start == 1 && firstChunk.complete(Unit)) writerWaiting.await()
        return part
      }
    }
    val repository = LocalSnapshotRepository(window)
    val koin = GlobalContext.get()
    val model = TimeNodeViewModel(
      SavedStateHandle(), repository, koin.get(), koin.get(), koin.get(), koin.get(),
      CompareSnapshotContributionUseCase(repository, koin.get(), CompareSnapshotItemsUseCase()), koin.get(), koin.get()
    )
    val app = SnapshotUpdatedAppItem(name, name, 1, 2)
    withTimeout(15_000) {
      coroutineScope {
        val reader = async { model.diffFor(app) }
        firstChunk.await()
        val writer = async(start = CoroutineStart.UNDISPATCHED) {
          SnapshotWrites.mutate {
            writerWaiting.complete(Unit)
            SnapshotDiffCache.mutateInputs {
              dao.snapshotTransaction {
                for (time in 1L..2L) {
                  val original = requireNotNull(dao.getSnapshot(time, name))
                  dao.update(original.copy(label = "replacement", services = replacement))
                }
              }
            }
          }
        }
        writer.await()
        // A stale result may be rejected; publishing a hybrid is never valid.
        reader.await()?.let {
          assertEquals(old, it.servicesDiff.old)
          assertEquals("[]", it.servicesDiff.new)
          assertEquals(name, it.labelDiff.new)
        }
      }
    }
    val fresh = requireNotNull(model.diffFor(app))
    assertEquals(replacement, fresh.servicesDiff.old)
    assertEquals(replacement, fresh.servicesDiff.new)
    assertEquals(0, fresh.added + fresh.removed + fresh.moved + fresh.changed)
  }

  @Test
  fun readableWideNonCandidateIsNeverLoaded() = withDatabase { dao ->
    val mediumServices = "[\"" + "s".repeat(96 * 1024) + "\"]"
    for (time in 1L..2L) {
      dao.insertSnapshots(
        listOf(
          row("medium", time).copy(services = mediumServices),
          row("updated", time, time),
          row("stable", time),
          row("also.stable", time)
        )
      )
    }
    val counted = CountingDao(dao)
    val repository = LocalSnapshotRepository(counted)
    val compare = CompareTrackedSnapshotListsUseCase(repository, compareLists)
    val expected = compare(repository.getSnapshots(1), repository.getSnapshots(2))
    counted.fullRows = 0
    assertEquals(expected, compare.byTimestamp(1, 2))
    assertEquals(2, counted.fullRows)
  }

  private class CountingDao(private val dao: LCDao) : LCDao by dao {
    var fullRows = 0
    var cacheRows = 0

    override suspend fun getSnapshotDiffs(names: List<String>) = dao.getSnapshotDiffs(names).also { cacheRows += it.size }

    override suspend fun getSnapshots(timestamp: Long): List<SnapshotItem> = dao.getSnapshots(timestamp).also { fullRows += it.size }

    override suspend fun getSnapshotsByIds(ids: List<Long>): List<SnapshotItem> = dao.getSnapshotsByIds(ids).also { fullRows += it.size }
  }

  private suspend fun measure(path: String, changed: Int, dao: CountingDao, run: suspend () -> Unit) {
    val runtime = Runtime.getRuntime()
    fun heap() = runtime.totalMemory() - runtime.freeMemory()
    runtime.gc()
    val before = heap()
    var peak = before
    val sampler = thread(name = "snapshot-comparison-heap") {
      try {
        while (!Thread.currentThread().isInterrupted) {
          peak = maxOf(peak, heap())
          Thread.sleep(2)
        }
      } catch (_: InterruptedException) {
        // The measured operation has finished.
      }
    }
    val start = SystemClock.elapsedRealtimeNanos()
    try {
      run()
    } finally {
      val elapsedMs = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000
      sampler.interrupt()
      sampler.join()
      peak = maxOf(peak, heap())
      println("SNAPSHOT_COMPARE path=$path changed=$changed fullRows=${dao.fullRows} heapBeforeBytes=$before heapPeakBytes=$peak elapsedMs=$elapsedMs")
    }
  }

  private fun row(name: String, time: Long, version: Long = 1) = SnapshotItem(
    id = null, packageName = name, timeStamp = time, label = name,
    versionName = "v$version", versionCode = version, isArchived = false, installedTime = 1,
    lastUpdatedTime = version, isSystem = false, abi = 0, targetApi = 34, nativeLibs = "[]",
    services = "[]", activities = "[]", receivers = "[]", providers = "[]",
    permissions = "[]", metadata = "[]", packageSize = 1024, compileSdk = 34, minSdk = 24
  )

  private fun withDatabase(block: suspend (LCDao) -> Unit) = withRoom { block(it.lcDao()) }

  private fun withRoom(block: suspend (LCDatabase) -> Unit) = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val database = Room.inMemoryDatabaseBuilder(context, LCDatabase::class.java).build()
    try {
      block(database)
    } finally {
      database.close()
    }
  }
}
