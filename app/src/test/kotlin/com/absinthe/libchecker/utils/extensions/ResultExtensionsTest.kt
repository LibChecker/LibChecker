package com.absinthe.libchecker.utils.extensions

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlinx.coroutines.CancellationException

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
