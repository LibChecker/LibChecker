package com.absinthe.libchecker.data.monitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NativeLoadsTest {
  private val loads = NativeLoads(100000)
  private fun start(pkg: String, time: Int = 101) {
    loads.recordStart(" $time.000 1000 77 88 I am_proc_start: [0,123,10123,$pkg:remote,activity,{$pkg/.Main}]")
  }

  private fun load(path: String, result: String = "ok", uid: Int = 10123) = loads.parse(" 102.000 $uid 123 99 D nativeloader: Load $path using class loader ns clns-2 (caller=base.apk): $result")

  @Test
  fun handlesSplitsExtractedLibrariesAndPrivateCopiesWithoutRetainingPaths() {
    start("com.test")
    val expected = NativeLoad(10123, 123, 101000, 102000, "com.test", "liba.so", tid = 99)
    for (path in listOf(
      "/data/app/~~token/com.test-abc/split_config.arm64_v8a.apk!/lib/arm64-v8a/liba.so",
      "/data/app/com.test-xyz/lib/arm64/liba.so",
      "liba.so"
    )) {
      assertEquals(expected, load(path))
    }
    assertEquals(expected.copy(privateCopy = true), load("/data/user/0/com.test/files/liba.so"))
    assertEquals("com.test", NativeLoads(0).parse("102.000 10123 123 99 D nativeloader: Load /data/app/com.test-id/base.apk!/lib/x86/liba.so using ns clns: ok")?.packageHint)
  }

  @Test
  fun acceptsOnlyFreshEventsAndMatchesTheProcessUid() {
    start("com.test")
    val other = requireNotNull(load("liba.so", uid = 10124))
    assertNull(other.packageHint)
    assertEquals(0L, other.started)
    assertEquals(true, other.isFresh(103500))
    assertEquals(false, other.isFresh(103501))
    assertEquals(false, other.isFresh(101999))
  }

  @Test
  fun rejectsOldProcessForeignPackagesSystemAndFailedLoads() {
    start("com.test")
    assertNull(load("/data/app/com.webview-id/base.apk!/lib/x86/libwebview.so"))
    assertNull(load("/system/lib/liba.so"))
    assertNull(load("/apex/runtime/liba.so"))
    assertNull(load("liba.so", "dlopen failed"))
    assertNull(load("liba.so", uid = 1000))
    assertNull(load("liba.so", uid = 99001))
    assertNull(load("not a library"))
    assertNull(loads.parse("99.000 10123 123 99 D nativeloader: Load libold.so using ns clns: ok"))
    start("com.second", 103)
    assertNull(load("liba.so"))
  }

  @Test
  fun readsStartTicksAfterTheFullProcessName() {
    val fields = (4..24).joinToString(" ") { if (it == 22) "12345678901" else it.toString() }
    assertEquals(12345678901L, processStartTicks("123 (app ) worker) S $fields"))
    assertNull(processStartTicks("123 (app) S 1 2"))
  }

  @Test
  fun reconnectKeepsOnlyVerifiedProcessesWithoutReplayingOldEvents() {
    var ticks: Long? = 17L
    var reads = 0
    val starts = mutableListOf<Long>()
    val reader = NativeLoads(100000, { _, _, time, _ -> starts.add(time) }) {
      reads++
      ticks
    }
    val event = "101.000 system 77 88 I am_proc_start: [0,123,10123,com.test,service,{com.test/.Sync}]"
    reader.recordStart(event)
    val first = requireNotNull(reader.resolve(10123, 123, 102000, "liba.so"))
    val resumed = reader.reopen(103000)
    assertNull(resumed.recordStart(event))
    assertNull(resumed.resolve(10123, 123, 102000, "liba.so"))
    assertEquals(1, reads)
    val next = requireNotNull(resumed.parse("104.000 10123 123 99 D nativeloader: Load libb.so using ns clns: ok"))
    assertEquals(first.started, next.started)
    assertEquals("com.test", next.packageHint)
    assertEquals(first.started, resumed.resolve(10123, 123, 104001, "libc.so")?.started)
    assertEquals(2, reads)
    assertEquals(listOf(101000L), starts)
    for (changed in listOf(18L, null)) {
      ticks = changed
      val reused = resumed.reopen(105000)
      val unknown = requireNotNull(reused.resolve(10123, 123, 106000, "libc.so"))
      assertNull(unknown.packageHint)
      assertEquals(0L, unknown.started)
      assertEquals(0L, starts.last())
      reused.recordStart(event.replace("101.000", "107.000"))
      assertEquals(107000L, reused.resolve(10123, 123, 108000, "liba.so")?.started)
    }
  }

  @Test
  fun onlyTheMeasuredLibraryGetsItsDurationRegardlessOfDeliveryOrder() {
    val timings = NativeTimings()
    val log = requireNotNull(load("liba.so"))
    val trace = log.copy(constructorNs = 42000)
    assertNull(timings.select(log))
    assertEquals(log, timings.complete(trace, 1297000))
    assertEquals(1297000L, timings.select(log.copy(tid = 0, timestamp = 102300)))
    assertEquals(1297000L, timings.select(trace))
    assertNull(timings.select(log.copy(name = "libdependency.so")))
    assertNull(timings.complete(trace, 1297000))
    assertNull(timings.select(log.copy(tid = 0, timestamp = 101900)))
    assertNull(timings.select(log.copy(privateCopy = true)))
    assertNull(timings.select(log.copy(tid = 35)))
    assertNull(timings.select(log.copy(pid = 321)))
    assertNull(timings.select(log.copy(started = 101500)))
    assertNull(timings.select(log.copy(timestamp = 104000)))
    assertNull(timings.select(trace.copy(constructorNs = 43000)))
    timings.clear()
    assertNull(timings.select(log))
  }

  @Test
  fun aReloadCannotReplaceTheDurationOfAnEarlierRow() {
    val timings = NativeTimings()
    val first = requireNotNull(load("liba.so")).copy(constructorNs = 42000)
    val later = first.copy(constructorNs = 43000, tid = first.tid + 1)
    timings.complete(first, 1000000)
    assertEquals(1000000L, timings.select(first))
    timings.select(first.copy(name = "libb.so"))
    timings.complete(later, 3000000)
    assertEquals(1000000L, timings.measured(first))
    assertEquals(3000000L, timings.measured(later))
    timings.clear()
    assertNull(timings.measured(first))
  }

  @Test
  fun lateMeasurementStaysWithTheLogRowAfterItLeavesTheHeader() {
    val timings = NativeTimings()
    val log = requireNotNull(load("liba.so"))
    assertNull(timings.select(log))
    timings.select(log.copy(name = "libb.so"))
    val trace = log.copy(constructorNs = 42000)
    assertNull(timings.complete(trace, 1000000))
    assertNull(timings.complete(trace.copy(constructorNs = 43000, tid = trace.tid + 1), 3000000))
    assertEquals(1000000L, timings.measured(log))
  }

  @Test
  fun historicalOrOtherProfileLogsDoNotSuppressTracing() {
    val health = NativeLogHealth(0)
    val event = requireNotNull(load("liba.so"))
    health.record(event, 110000)
    health.record(event.copy(name = "libb.so"), 110001)
    health.record(event.copy(uid = 1010123, timestamp = 110000), 110002)
    health.record(event.copy(uid = 1010123, timestamp = 110000, name = "libc.so"), 110003)
    assertEquals(false, health.supported(110004))
  }

  @Test
  fun onlyRepeatedEvidencePausesTracingAndSilenceRestoresIt() {
    val health = NativeLogHealth(0)
    val event = requireNotNull(load("liba.so"))
    health.record(event, 102000)
    assertEquals(false, health.supported(102000))
    health.record(event.copy(name = "libb.so"), 102050)
    assertEquals(true, health.supported(102050))
    assertEquals(false, health.supported(202050))
    health.record(event.copy(timestamp = 202051), 202051)
    assertEquals(false, health.supported(202051))
  }
}
