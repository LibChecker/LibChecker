package com.absinthe.libchecker.data.monitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceChangesTest {
  private val changes = ServiceChanges<String>()
  private val service = RunningService("app/.Sync", 10010, 100, false)

  private fun ServiceChanges<String>.update(items: List<RunningService<String>>): List<RunningService<String>> {
    for (item in items) add(item.name, item.uid, item.since, item.foreground)
    return finish()
  }

  @Test
  fun ignoresBaselineAndDemotionButReportsForegroundPromotionAndRestart() {
    val promoted = service.copy(foreground = true)
    val restarted = service.copy(since = 200)
    assertTrue(changes.update(listOf(service)).isEmpty())
    assertEquals(listOf(promoted), changes.update(listOf(promoted)))
    assertTrue(changes.update(listOf(promoted)).isEmpty())
    assertTrue(changes.update(listOf(service)).isEmpty())
    assertEquals(listOf(restarted), changes.update(listOf(restarted)))
  }

  @Test
  fun reorderedSnapshotsDoNotReplayExistingServices() {
    val other = service.copy(name = "app/.Push")
    changes.update(listOf(service, other))
    assertTrue(changes.update(listOf(other, service)).isEmpty())
    assertTrue(changes.update(listOf(other, service)).isEmpty())
    val promoted = other.copy(foreground = true)
    assertEquals(listOf(promoted), changes.update(listOf(service, promoted)))
  }

  @Test
  fun separatesUsersAndRebuildsBaselineOnWake() {
    val workProfile = service.copy(uid = 1010010)
    changes.update(listOf(service))
    assertEquals(listOf(workProfile), changes.update(listOf(service, workProfile)))
    changes.update(emptyList())
    assertEquals(listOf(service), changes.update(listOf(service)))
    changes.clear()
    assertTrue(changes.update(listOf(workProfile)).isEmpty())
  }
}
