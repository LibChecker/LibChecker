package com.absinthe.libchecker.services

import org.junit.Assert.assertEquals
import org.junit.Test

class ComponentBadgeTest {
  @Test
  fun loadTimeRoundsAcrossUnitBoundaries() {
    assertEquals("<1 μs", formatLoadTime(850))
    assertEquals("38 μs", formatLoadTime(38_100))
    assertEquals("999 μs", formatLoadTime(999_499))
    assertEquals("1.0 ms", formatLoadTime(999_500))
    assertEquals("1.3 ms", formatLoadTime(1_297_000))
    assertEquals("12.8 ms", formatLoadTime(12_846_000))
    assertEquals("129 ms", formatLoadTime(128_600_000))
    assertEquals("1.00 s", formatLoadTime(999_500_000))
    assertEquals("1.35 s", formatLoadTime(1_350_000_000))
  }
}
