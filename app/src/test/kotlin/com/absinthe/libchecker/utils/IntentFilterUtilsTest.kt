package com.absinthe.libchecker.utils

import com.absinthe.libchecker.annotation.RECEIVER
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class IntentFilterUtilsTest {
  @Test fun unavailablePackageParserOnlyDropsTheAffectedSplit() {
    var missing = 0
    val components = IntentFilterUtils.readComponents(
      listOf("base", "broken", "split"),
      onIncomplete = { missing++ }
    ) { path ->
      if (path == "broken") throw NoSuchMethodError("PackageParser")
      listOf(ParsedComponent(RECEIVER, path, emptyList()))
    }

    assertEquals(listOf("base", "split"), components.map { it.className }.toList())
    assertEquals(1, missing)
  }

  @Test fun cancellationAndUnrelatedErrorsEscapeTheArchiveBoundary() {
    for (failure in listOf(CancellationException(), AssertionError())) {
      val thrown = assertThrows(failure.javaClass) {
        IntentFilterUtils.readComponents(listOf("base")) { throw failure }.toList()
      }
      assertSame(failure, thrown)
    }
  }
}
