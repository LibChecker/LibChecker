package com.absinthe.libchecker.utils.extensions

import java.io.IOException
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ResultExtensionsTest {
  @Test
  fun recoversOnlyOrdinaryExceptions() {
    assertEquals("retry", Result.failure<String>(IOException()).getOrElseRecoverable { "retry" })
    for (failure in listOf(CancellationException(), AssertionError())) {
      val result = runCatching { Result.failure<String>(failure).getOrElseRecoverable { "retry" } }
      assertSame(failure, result.exceptionOrNull())
    }
  }
}
