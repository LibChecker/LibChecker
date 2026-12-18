package com.absinthe.libchecker.data.monitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ForegroundTaskTest {
  @Test
  fun neverCollectsAcrossUserSwitchOrWhenScreenStateIsUnknown() {
    assertEquals(true, monitorScreenActive(true, { false }, 10) { 10 })
    assertEquals(false, monitorScreenActive(true, { true }, 10) { 10 })
    assertEquals(false, monitorScreenActive(false, { error("asleep") }, 10) { 10 })
    assertEquals(false, monitorScreenActive(true, { false }, 10) { 0 })
    assertEquals(false, monitorScreenActive(true, { false }, 10) { throw SecurityException() })
  }

  @Test
  fun nativeMapsStayWithinTheMonitoringUserEvenForVisibleProfiles() {
    assertEquals("app", nativeTarget("app", 10, 10))
    assertNull(nativeTarget("work", 10, 0))
  }

  private class Task(val primary: Boolean, val focused: Boolean)

  private val top = Task(true, true)
  private val secondary = Task(false, true)
  private val unfocused = Task(true, false)
  private val limits = mutableListOf<Int>()

  private fun select(vararg tasks: Task, hasFocusField: Boolean = true) = foregroundTask(
    query = { limit ->
      limits.add(limit)
      tasks.take(limit)
    },
    onDisplay = { it.primary },
    focused = { !hasFocusField || it.focused }
  )

  @Test
  fun readsOneTaskOnTheCommonPath() {
    assertSame(top, select(top, secondary))
    assertSame(unfocused, select(unfocused, top, hasFocusField = false))
    assertEquals(listOf(1, 1), limits)
  }

  @Test
  fun keepsFocusedTaskAndDisplayFallbacks() {
    assertSame(top, select(secondary, unfocused, top))
    assertSame(top, select(unfocused, top))
    assertSame(unfocused, select(secondary, unfocused, Task(true, false)))
    assertNull(select(secondary))
    assertNull(select())
  }
}
