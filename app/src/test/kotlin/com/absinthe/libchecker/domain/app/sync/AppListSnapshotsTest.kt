package com.absinthe.libchecker.domain.app.sync

import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.list.model.AppListEntry
import com.absinthe.libchecker.domain.app.model.PackageDisplayChange
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

class AppListSnapshotsTest {
  private val scope = CoroutineScope(Dispatchers.Unconfined)
  private val app = LCItem("one", "One", "1", 1, 1, 1, false, 0, -1, 35, 0)
  private val room = MutableStateFlow(listOf(app))
  private val snapshots = AppListSnapshots(room, scope)
  private val displayed = mutableListOf<List<AppListEntry>>()

  init {
    snapshots.displayItems.onEach { displayed.add(it.items) }.launchIn(scope)
  }

  @AfterTest
  fun close() {
    scope.cancel()
  }

  @Test
  fun overlappingWritesPublishOnlyTheFinalRows() {
    snapshots.beginWrite()
    room.value = emptyList()
    snapshots.beginWrite()
    snapshots.endWrite(changed = true)
    room.value = listOf(app.copy(label = "Updated"))
    assertEquals<List<List<AppListEntry>>>(listOf(listOf(app)), displayed)
    snapshots.endWrite(changed = false)
    assertEquals<List<List<AppListEntry>>>(listOf(listOf(app), room.value), displayed)
  }

  @Test
  fun replacementRefreshesPackageStateOnceEvenWithIdenticalRows() {
    snapshots.beginWrite()
    snapshots.endWrite(changed = true)
    snapshots.beginWrite()
    snapshots.endWrite(changed = false)
    assertEquals<List<List<AppListEntry>>>(listOf(listOf(app), listOf(app)), displayed)
  }

  @Test
  fun displayDeltaNeverReleasesOldRowsWhileWaitingForTheCommittedRoomRead() {
    val reads = MutableSharedFlow<List<LCItem>>(extraBufferCapacity = 1)
    val changes = MutableStateFlow(PackageDisplayChange())
    val delayed = AppListSnapshots(reads, scope, changes)
    val emitted = mutableListOf<AppListSnapshots.Snapshot>()
    delayed.displayItems.onEach { emitted.add(it) }.launchIn(scope)
    reads.tryEmit(listOf(app))
    delayed.beginWrite()
    changes.value = PackageDisplayChange(1, setOf("one"))
    delayed.endWrite(true, setOf("one"))
    changes.value = PackageDisplayChange(2, setOf("other"))
    assertEquals(1, emitted.size)
    reads.tryEmit(listOf(app.copy(versionCode = 2)))
    assertEquals(2, emitted.size)
    assertEquals(2L, emitted.last().items.single().versionCode)
    assertEquals(2L, emitted.last().display.revision)
    assertEquals(mapOf("one" to 1L), emitted.last().replacements)
  }

  @Test
  fun delayedRoomReadKeepsReplacementsAcrossRefreshesUntilDisplayed() {
    val reads = MutableSharedFlow<List<LCItem>>(extraBufferCapacity = 1)
    val delayed = AppListSnapshots(reads, scope)
    val emitted = mutableListOf<AppListSnapshots.Snapshot>()
    delayed.displayItems.onEach { emitted.add(it) }.launchIn(scope)
    reads.tryEmit(listOf(app))
    delayed.beginWrite()
    delayed.endWrite(true, setOf("one"))
    delayed.beginWrite()
    delayed.endWrite(false)
    delayed.beginWrite()
    delayed.endWrite(true, setOf("two"))
    reads.tryEmit(listOf(app))
    assertEquals(2, emitted.size)
    assertEquals(mapOf("one" to 1L, "two" to 2L), emitted.last().replacements)
    delayed.onFeedbackHandled(1)
    delayed.beginWrite()
    delayed.endWrite(true, setOf("one"))
    reads.tryEmit(listOf(app))
    assertEquals(mapOf("two" to 2L, "one" to 3L), emitted.last().replacements)
    delayed.onFeedbackHandled(3)
    delayed.beginWrite()
    delayed.endWrite(false)
    reads.tryEmit(listOf(app))
    assertEquals(emptyMap<String, Long>(), delayed.latest?.replacements)
  }

  @Test
  fun featureWritesReachLoadingWithoutRebuildingRows() {
    val loadingRows = mutableListOf<List<AppListEntry>>()
    snapshots.items.onEach { loadingRows.add(it) }.launchIn(scope)
    assertEquals(1, room.subscriptionCount.value)
    room.value = listOf(app.copy(features = 42))
    assertEquals(room.value, loadingRows.last())
    assertEquals(room.value, snapshots.latest?.items)
    assertEquals(42, snapshots.currentItem(app).features)
    assertEquals(1, displayed.size)
    room.value = listOf(app.copy(installedTime = 2))
    assertEquals(room.value, displayed.last())
  }

  @Test
  fun failedReloadKeepsSearchDataEvenWhenRoomRepeatsTheSameRows() {
    snapshots.beginWrite()
    snapshots.endWrite(changed = false)
    assertEquals<List<List<AppListEntry>>>(listOf(listOf(app)), displayed)
    assertEquals(listOf(app), snapshots.latest?.items)
  }

  @Test
  fun pendingAdapterDiffDoesNotMixFeaturesAcrossVersions() {
    room.value = listOf(app.copy(versionCode = 2, features = 42))
    assertEquals(app, snapshots.currentItem(app))
  }

  @Test
  fun canceledWriteStillReconcilesCommittedRowsAndRejectsStaleReplay() {
    snapshots.beginWrite()
    val recreated = mutableListOf<List<AppListEntry>>()
    snapshots.displayItems.onEach { recreated.add(it.items) }.launchIn(scope)
    assertEquals(0, recreated.size)
    room.value = emptyList()
    snapshots.endWrite(changed = false)
    assertEquals<List<List<AppListEntry>>>(listOf(room.value), recreated)
    assertEquals(room.value, displayed.last())
  }
}
