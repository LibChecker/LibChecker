package com.absinthe.libchecker.domain.app.sync

import com.absinthe.libchecker.domain.app.model.PackageChangeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppListChangeRequestQueueTest {
  private val queue = AppListChangeRequestQueue()

  @Test
  fun initializationReplaysTheLastChangeForEachPackageOnce() {
    val removed = PackageChangeState.Removed("one")
    val added = PackageChangeState.Added("two")
    assertNull(queue.start(listOf(PackageChangeState.Added("one")), defer = true))
    assertNull(queue.start(listOf(added), defer = true))
    assertNull(queue.start(listOf(removed), defer = true))

    val request = checkNotNull(queue.takeDeferred())
    val sync = queue.buildSyncRequests(request).single() as SyncAppListChangesUseCase.Request.ApplyPackageChanges
    assertEquals(setOf(removed, added), sync.changes.toSet())
    assertEquals(2, sync.changes.size)
    assertNull(queue.takeDeferred())
  }

  @Test
  fun finishingAnOlderRefreshCannotConsumeANewerInstall() {
    val previous = checkNotNull(queue.start(null, defer = false))
    val added = PackageChangeState.Added("new")
    val next = checkNotNull(queue.start(listOf(added), defer = false))
    queue.consumeSyncedRequest(previous)
    assertEquals(emptyList<SyncAppListChangesUseCase.Request>(), queue.buildSyncRequests(previous))
    val sync = queue.buildSyncRequests(next).first() as SyncAppListChangesUseCase.Request.ApplyPackageChanges
    assertEquals(listOf(added), sync.changes)
    assertEquals(SyncAppListChangesUseCase.Request.RefreshAll, queue.buildSyncRequests(next).last())
  }

  @Test
  fun fullRefreshRequestedDuringInitializationSurvivesLaterEvents() {
    queue.start(null, defer = true)
    queue.start(listOf(PackageChangeState.Added("new")), defer = true)
    val request = checkNotNull(queue.takeDeferred())
    assertEquals(SyncAppListChangesUseCase.Request.RefreshAll, queue.buildSyncRequests(request).last())
  }
}
