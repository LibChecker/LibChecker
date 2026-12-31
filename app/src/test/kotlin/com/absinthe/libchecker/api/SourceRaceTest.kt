package com.absinthe.libchecker.api

import com.absinthe.libchecker.api.request.NetworkFailure
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.settings.repository.GitHubCredentialsRepository
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody

class SourceRaceTest {
  private val sources = ApiUrls.rulesSources(Constants.REPO_GITHUB)

  @Test fun comparesOnlyAlreadyRunningMirrorsAndDoesNotProbeTheApi() = runBlocking {
    val second = CompletableDeferred<Unit>()
    val calls = mutableListOf<String>()
    val result = SourceRace(10).fetch<Int>(sources, version = { it }) {
      calls.add(it)
      if (it == sources.first()) {
        second.await()
        delay(20)
        51
      } else {
        second.complete(Unit)
        50
      }
    }
    assertEquals(51, result)
    assertEquals(sources.take(2), calls)
    calls.clear()
    SourceRace().fetch<Int>(sources, version = { it }) {
      calls.add(it)
      51
    }
    assertEquals(listOf(sources.first()), calls)
  }

  @Test fun slowAndFailingHostsAreTrackedIndependentlyAndRecover() {
    var time = 100L
    val history = SourceHistory { time }
    history.success(1, "a", 950)
    history.success(1, "b", 120)
    assertTrue(history.delay(1, "a", 800) > 950)
    assertTrue(history.delay(1, "b", 800) < 800)
    assertEquals(800L, history.delay(2, "a", 800))
    repeat(2) { history.failed(1, "a") }
    history.demote(1, "c")
    assertTrue(history.preferMirror(1, "a", "b"))
    assertTrue(!history.preferMirror(2, "a", "b"))
    time += 60_001
    assertTrue(!history.preferMirror(1, "a", "b"))
  }

  @Test fun overlappingReadsShareWorkAndSurviveOneCallerLeaving() = runBlocking {
    val flight = InFlight<String, Int>()
    val ready = CompletableDeferred<Int>()
    var count = 0
    suspend fun read() = flight.get("key") {
      count++
      ready.await()
    }
    val first = async { read() }
    val joined = async { read() }
    val abandoned = async { read() }
    yield()
    abandoned.cancelAndJoin()
    ready.complete(10)
    assertEquals(10, first.await())
    assertEquals(10, joined.await())
    assertEquals(1, count)
    assertEquals(20, flight.get("key") { 20 })
    val started = CompletableDeferred<Unit>()
    val owner = launch {
      flight.get("key") {
        started.complete(Unit)
        awaitCancellation()
      }
    }
    started.await()
    val follower = async { flight.get("key") { 30 } }
    yield()
    owner.cancelAndJoin()
    assertEquals(30, withTimeout(2000) { follower.await() })
  }

  @Test fun slowPrimaryIsCancelledAndOnlyDemotedOnItsNetwork() = runBlocking {
    var network = 1L
    val race = SourceRace(10) { network }
    var cancelled = false
    val calls = mutableListOf<String>()
    val winner = withTimeout(2000) {
      race.fetch(sources) {
        calls += it
        if (it == sources.first()) {
          try {
            awaitCancellation()
          } finally {
            cancelled = true
          }
        }
        it
      }
    }
    assertTrue(cancelled)
    assertEquals(sources.take(2), calls)
    assertEquals(sources[1], winner)
    assertEquals(sources[1], race.fetch(sources) { it })
    network++
    assertEquals(sources[0], race.fetch(sources) { it })
  }

  @Test fun failedMirrorDoesNotSpendQuotaWhilePrimaryCanStillWin() = runBlocking {
    val mirrorStarted = CompletableDeferred<Unit>()
    val calls = mutableListOf<String>()
    val result = withTimeout(2000) {
      SourceRace(10).fetch(sources, retry = { false }) {
        calls += it
        if (it == sources[1]) {
          mirrorStarted.complete(Unit)
          throw NetworkFailure.Http(404)
        }
        mirrorStarted.await()
        it
      }
    }
    assertEquals(sources.first(), result)
    assertEquals(sources.take(2), calls)
  }

  @Test fun apiStartsOnlyAfterBothStalledAttemptsTimeOut() = runBlocking {
    val stopped = mutableSetOf<String>()
    val result = withTimeout(2000) {
      SourceRace(10).fetch(sources, timeoutMillis = 80) {
        if (it != sources.last()) {
          try {
            awaitCancellation()
          } finally {
            stopped.add(it)
          }
        }
        assertEquals(sources.take(2).toSet(), stopped)
        it
      }
    }
    assertEquals(sources.last(), result)
  }

  @Test fun callerCancellationDoesNotStartAnotherSource() = runBlocking {
    val started = CompletableDeferred<Unit>()
    val calls = mutableListOf<String>()
    val job = launch {
      SourceRace().fetch<Unit>(sources) {
        calls += it
        started.complete(Unit)
        awaitCancellation()
      }
    }
    started.await()
    job.cancelAndJoin()
    assertEquals(listOf(sources[0]), calls)
  }

  @Test fun exhaustedAnonymousQuotaResumesAfterResetAndDoesNotBlockToken() = runBlocking {
    var clock = 100L
    val credentials = object : GitHubCredentialsRepository {
      override var token = ""
      override val version = 0
      override fun authorizationHeaderFor(url: String) = token.takeIf { it.isNotEmpty() }
    }
    val calls = mutableListOf<Request>()
    val client = OkHttpClient.Builder()
      .addInterceptor(GitHubApiInterceptor(credentials) { clock })
      .addInterceptor { chain ->
        calls.add(chain.request())
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
          .code(200).message("OK").header("X-RateLimit-Remaining", "0")
          .header("X-RateLimit-Reset", "120").body(ResponseBody.EMPTY).build()
      }.build()
    fun fetch(url: String) = client.newCall(Request.Builder().url(url).build()).execute().use { it.code }
    val api = ApiUrls.file(ApiUrls.rulesSources(Constants.REPO_GITLAB, data = true).last(), "manifest.json")
    assertEquals("https://api.github.com/repos/LibChecker/LibChecker-Rules/contents/manifest.json?ref=rules-data", api)
    assertEquals(200, fetch(api))
    assertEquals(429, fetch(api))
    assertEquals(1, calls.size)
    credentials.token = "Bearer test"
    assertEquals(200, fetch(api))
    assertEquals("Bearer test", calls.last().header("Authorization"))
    assertEquals("application/vnd.github.raw+json", calls.last().header("Accept"))
    for (root in sources.take(2) + ApiUrls.ASSETS_REPO_FALLBACK_BASE_URL) {
      assertEquals(200, fetch(root))
      assertNull(calls.last().header("Authorization"))
    }
    credentials.token = ""
    clock = 120
    assertEquals(200, fetch(api))
  }
}
