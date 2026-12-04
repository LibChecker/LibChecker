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
    assertNull(queue.start(PackageChangeState.Added("one"), defer = true))
    assertNull(queue.start(added, defer = true))
    assertNull(queue.start(removed, defer = true))

    val request = checkNotNull(queue.takeDeferred())
    val sync = queue.buildSyncRequest(request) as SyncAppListChangesUseCase.Request.ApplyPackageChanges
    assertEquals(setOf(removed, added), sync.changes.toSet())
    assertEquals(2, sync.changes.size)
    assertNull(queue.takeDeferred())
  }

  @Test
  fun finishingAnOlderRefreshCannotConsumeANewerInstall() {
    val previous = checkNotNull(queue.start(null, defer = false))
    val added = PackageChangeState.Added("new")
    val next = checkNotNull(queue.start(added, defer = false))
    queue.consumeSyncedRequest(previous)
    assertNull(queue.buildSyncRequest(previous))
    val sync = queue.buildSyncRequest(next) as SyncAppListChangesUseCase.Request.ApplyPackageChanges
    assertEquals(listOf(added), sync.changes)
  }

  @Test
  fun fullRefreshRequestedDuringInitializationSurvivesLaterEvents() {
    queue.start(null, defer = true)
    queue.start(PackageChangeState.Added("new"), defer = true)
    val request = checkNotNull(queue.takeDeferred())
    assertEquals(SyncAppListChangesUseCase.Request.RefreshAll, queue.buildSyncRequest(request))
  }
}
