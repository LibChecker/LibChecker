package com.absinthe.libchecker.api

import com.absinthe.libchecker.api.request.NetworkFailure
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl

/** Race two public mirrors. The metered API is eligible only after both have failed. */
class SourceRace(
  private val delayMillis: Long = 800,
  private val network: () -> Long = { 0L }
) {
  private val history = SourceHistory()

  internal fun stallTimeout(url: String): Long = history.delay(network(), url.toHttpUrl().host, delayMillis).coerceAtLeast(800)

  suspend fun <T> fetch(
    sources: List<String>,
    timeoutMillis: Long = 8_000,
    retry: (Exception) -> Boolean = { it is NetworkFailure || it is IOException },
    version: ((T) -> Int)? = null,
    request: suspend (String) -> T
  ): T = coroutineScope {
    require(sources.isNotEmpty())
    val id = network()
    val hosts = sources.map { it.toHttpUrl().host }
    val paired = sources.size > 1 && hosts[1] != "api.github.com"
    val order = sources.indices.toMutableList()
    if (paired && history.preferMirror(id, hosts[0], hosts[1])) {
      order[0] = 1
      order[1] = 0
    }
    val primary = order.first()
    val wait = history.delay(id, hosts[primary], delayMillis)
    fun start(index: Int) = async {
      val start = System.nanoTime()
      try {
        val result = withTimeoutOrNull(timeoutMillis) { Result.success(request(sources[index])) }
          ?: throw NetworkFailure.Transport(SocketTimeoutException("Source timed out"))
        history.success(id, hosts[index], (System.nanoTime() - start) / 1_000_000)
        result
      } catch (failure: Exception) {
        if (failure is NetworkFailure.Transport || failure is IOException) history.failed(id, hosts[index])
        Result.failure(failure)
      }
    }

    val pending = mutableMapOf(primary to start(primary))
    var next = 1
    var terminal: Exception? = null
    try {
      while (pending.isNotEmpty()) {
        val reply = if (next == 1 && paired) {
          withTimeoutOrNull(wait) { primary to pending.getValue(primary).await() }
        } else {
          select<Pair<Int, Result<T>>> {
            pending.forEach { (index, task) -> task.onAwait { index to it } }
          }
        }
        if (reply != null) {
          val (index, result) = reply
          pending.remove(index)
          val failure = result.exceptionOrNull()
          if (failure == null) {
            val winner = result.getOrThrow()
            // Only compare a mirror already in flight. Never spend quota to check freshness.
            if (version != null && pending.isNotEmpty()) {
              val other = withTimeoutOrNull(180) { pending.values.single().await() }?.getOrNull()
              if (other != null && version(other) > version(winner)) return@coroutineScope other
            }
            if (paired && index == order[1] && pending[primary]?.isActive != false) {
              history.demote(id, hosts[primary])
            }
            return@coroutineScope winner
          }
          ensureActive()
          if (failure !is Exception || failure is CancellationException) throw failure
          if (!retry(failure)) {
            if (failure !is NetworkFailure) throw failure
            terminal = failure
          }
          if (pending.isNotEmpty()) continue
          terminal?.let { throw it }
          if (next == order.size) throw failure
        }
        val index = order[next++]
        pending[index] = start(index)
      }
      error("No sources remaining")
    } finally {
      pending.values.forEach { it.cancel() }
    }
  }
}

/** Keep a bounded, process-local estimate for each network and host. */
internal class SourceHistory(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
  private data class Sample(var latency: Long = 0, var failures: Int = 0, var retryAt: Long = 0)
  private val samples = object : LinkedHashMap<Pair<Long, String>, Sample>(32, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<Long, String>, Sample>) = size > 32
  }

  @Synchronized fun success(id: Long, host: String, elapsed: Long) {
    val sample = samples.getOrPut(id to host) { Sample() }
    sample.failures = 0
    sample.retryAt = 0
    // A memory or disk hit tells us nothing about the remote host.
    if (elapsed >= 20) sample.latency = if (sample.latency == 0L) elapsed else (3 * sample.latency + elapsed) / 4
  }

  @Synchronized fun failed(id: Long, host: String) {
    val sample = samples.getOrPut(id to host) { Sample() }
    if (++sample.failures >= 2) demote(id, host)
  }

  @Synchronized fun demote(id: Long, host: String) {
    samples.getOrPut(id to host) { Sample() }.retryAt = now() + 60_000
  }

  @Synchronized fun preferMirror(id: Long, first: String, second: String): Boolean {
    val time = now()
    return (samples[id to first]?.retryAt ?: 0) > time && (samples[id to second]?.retryAt ?: 0) <= time
  }

  @Synchronized fun delay(id: Long, host: String, initial: Long): Long {
    val latency = samples[id to host]?.latency ?: return initial
    return if (latency == 0L) initial else (latency * 3 / 2).coerceIn(350L, 1_800L)
  }
}
