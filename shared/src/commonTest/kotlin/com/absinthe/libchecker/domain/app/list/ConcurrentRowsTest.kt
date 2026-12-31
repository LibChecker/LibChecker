package com.absinthe.libchecker.domain.app.list

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking

class ConcurrentRowsTest {
  @Test
  fun overlappingViewportAndBackgroundClaimsShareOneOwner() = runBlocking {
    val rows = ConcurrentRows<Any>()
    val start = CompletableDeferred<Unit>()
    val claims = List(32) {
      async(Dispatchers.Default) {
        val candidate = Any()
        start.await()
        val existing = rows.putIfAbsent("package", candidate)
        (existing ?: candidate) to (existing == null)
      }
    }
    start.complete(Unit)
    val results = claims.awaitAll()
    val owner = results.single { it.second }.first
    for ((observed, _) in results) assertSame(owner, observed)
    assertSame(owner, rows["package"])

    // The viewport can start reading while the full pass is still adding packages.
    val reading = rows.iterator()
    rows.putIfAbsent("other", Any())
    assertSame(owner, reading.asSequence().single { it.key == "package" }.value)
    assertEquals(setOf("package", "other"), rows.iterator().asSequence().map { it.key }.toSet())
  }
}
