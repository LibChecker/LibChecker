package com.absinthe.libchecker.snapshot

import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.PERMISSION
import com.absinthe.libchecker.domain.app.detail.model.LibStringItem
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotItemsUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotListsUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.SnapshotChangeSink
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.visitChanges
import com.absinthe.libchecker.domain.snapshot.model.ADDED
import com.absinthe.libchecker.domain.snapshot.model.CHANGED
import com.absinthe.libchecker.domain.snapshot.model.MOVED
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.SelectSnapshotRepresentativeAppsUseCase
import com.absinthe.libchecker.protocol.Snapshot
import com.absinthe.libchecker.utils.dex.DexEntryInfo
import com.absinthe.libchecker.utils.dex.ResourceEntryInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.ByteString.Companion.decodeHex

class SnapshotEngineTest {
  private val sample = Snapshot(
    packageName = "sample",
    versionCode = 1,
    timeStamp = 1,
    activities = """["old.Main"]""",
    services = "[]",
    receivers = "[]",
    providers = "[]",
    permissions = "[]",
    metadata = "[]",
    nativeLibs = """[{"name":"lib.so","size":1}]""",
    statsVersion = 2,
    dexStatsAvailable = true,
    resourceStatsAvailable = true,
    dexInfo = """[{"name":"base/classes.dex","size":1,"classCount":0,"crc32":1}]""",
    resourceInfo = """[{"name":"base/resources.arsc","size":2,"crc32":2}]""",
    resourcesSize = 2
  )

  private fun records(vararg rows: Snapshot): List<ArchiveRecord> {
    val buffer = Buffer()
    rows.forEach { SnapshotArchive.write(it, buffer) }
    return generateSequence { SnapshotArchive.readRecord(buffer) }.toList()
  }

  @Test fun comparesArchivesWithoutRoomAndEmitsTheSameChangesAsTheSummary() = runBlocking {
    val next = sample.copy(
      timeStamp = 2,
      versionCode = 2,
      activities = """["new.Main"]""",
      permissions = """["camera"]""",
      nativeLibs = """[{"name":"lib.so","size":2}]""",
      dexInfo = sample.dexInfo.replace("crc32\":1", "crc32\":3"),
      resourceInfo = sample.resourceInfo.replace("crc32\":2", "crc32\":4")
    )
    val before = records(sample.copy(packageName = "removed"), sample.copy(versionCode = 2), sample)
    val after = records(next, next.copy(packageName = "added"))
    val compare = CompareSnapshotListsUseCase(CompareSnapshotItemsUseCase())
    val rows = compare(before, after, setOf("sample"))
    assertEquals(listOf("removed", "added", "sample"), rows.map { it.packageName })
    assertTrue(rows.first().deleted)
    assertTrue(rows[1].newInstalled)
    val diff = rows.last()
    assertTrue(diff.isTrackItem)
    assertFalse(diff.comparisonIncomplete)
    val original = diff.copy()
    val events = mutableListOf<String>()
    diff.visitChanges(object : SnapshotChangeSink {
      override fun named(type: Int, status: Int, old: LibStringItem?, new: LibStringItem?) {
        events += "$type/$status/${old?.size}/${new?.size}"
      }

      override fun component(type: Int, status: Int, old: String?, new: String?) {
        events += "$type/$status/$old/$new"
      }

      override fun dex(status: Int, old: DexEntryInfo?, new: DexEntryInfo?, split: Boolean) {
        events += "dex/$status/${old?.crc32}/${new?.crc32}/$split"
      }

      override fun resource(status: Int, old: ResourceEntryInfo?, new: ResourceEntryInfo?, split: Boolean) {
        events += "resource/$status/${old?.crc32}/${new?.crc32}/$split"
      }

      override fun resourceSize(old: Long, new: Long) = error("Unexpected size change")
    })
    assertEquals(
      listOf("$NATIVE/$CHANGED/1/2", "$ACTIVITY/$MOVED/old.Main/new.Main", "$PERMISSION/$ADDED/null/camera", "dex/$CHANGED/1/3/false", "resource/$CHANGED/2/4/false"),
      events
    )
    assertEquals(listOf(1, 0, 3, 1), listOf(diff.added, diff.removed, diff.changed, diff.moved))
    assertEquals(original, diff)
  }

  @Test fun representativeSelectionUsesTheLastDuplicateAndIgnoresUnavailableStatistics() {
    val before = records(sample.copy(versionCode = 9), sample, sample.copy(packageName = "other"))
    val after = records(
      sample.copy(timeStamp = 2, statsVersion = 0, dexInfo = "[]", resourceInfo = "[]"),
      sample.copy(timeStamp = 2, packageName = "other", versionCode = 2)
    )
    assertEquals(listOf("other"), SelectSnapshotRepresentativeAppsUseCase()(before, after, setOf("sample")))
  }

  @Test fun archiveViewRetainsUnsignedFieldsAndUnknownWireData() {
    val message = sample.copy(abi = -1, targetApi = 65535, unknownFields = "e00107".decodeHex())
    val row = records(message).single()
    assertEquals((-1).toShort(), row.targetApi)
    val buffer = Buffer()
    SnapshotArchive.write(row.message, buffer)
    assertEquals(message, SnapshotArchive.read(buffer))
  }

  @Test fun malformedStatisticsAreIsolatedAndLegacyRowsRemainComparable() {
    val (badDex, badResources, legacy) = records(
      sample.copy(dexInfo = sample.dexInfo.replace("base/", "../")),
      sample.copy(resourcesSize = 3),
      sample.copy(statsVersion = 1)
    )
    assertFalse(badDex.hasDexStats())
    assertTrue(badDex.hasResourceStats())
    assertTrue(badResources.hasDexStats())
    assertFalse(badResources.hasResourceStats())
    assertEquals(0L, badResources.resourcesSize)
    assertEquals(0, legacy.statsVersion)
    assertEquals("[]", legacy.dexInfo)
    assertFalse(legacy.hasResourceStats())
    val compare = CompareSnapshotItemsUseCase()
    assertTrue(checkNotNull(compare(badDex, badResources, emptySet())).comparisonIncomplete)
    assertTrue(checkNotNull(compare(legacy, records(sample).single(), emptySet())).isNothingChanged())
  }
}
