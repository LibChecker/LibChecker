package com.absinthe.libchecker.data.monitor

import com.squareup.wire.ProtoAdapter
import com.squareup.wire.ProtoWriter
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.SequenceInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import okio.Buffer
import okio.ByteString.Companion.toByteString

class NativeTraceTest {
  private fun message(write: ProtoWriter.() -> Unit): ByteArray {
    val data = Buffer()
    ProtoWriter(data).apply(write)
    return data.readByteArray()
  }

  private fun ProtoWriter.writeByteArray(tag: Int, bytes: ByteArray) {
    ProtoAdapter.BYTES.encodeWithTag(this, tag, bytes.toByteString())
  }

  private fun trace(vararg markers: String, tid: Int = 456, time: Long = 1234567890, lost: Boolean = false) = message {
    writeByteArray(
      1,
      message {
        ProtoAdapter.UINT64.encodeWithTag(this, 8, 123)
        writeByteArray(
          1,
          message {
            if (lost) ProtoAdapter.BOOL.encodeWithTag(this, 3, true)
            for (marker in markers) {
              writeByteArray(
                2,
                message {
                  ProtoAdapter.UINT32.encodeWithTag(this, 2, tid) // ftrace records a thread ID. The marker carries the process ID.
                  writeByteArray(3, message { ProtoAdapter.STRING.encodeWithTag(this, 2, marker) })
                  ProtoAdapter.UINT64.encodeWithTag(this, 1, time)
                }
              )
            }
          }
        )
      }
    )
  }

  @Test
  fun handoffDropsReplayedConstructorsButKeepsReloadsAndOtherProcesses() {
    val events = TraceEvents()
    val path = "/data/app/com.example-abc/lib/arm64/libfoo.so"
    assertEquals(true, events.add(42, 100, path))
    assertEquals(true, events.add(42, 200, path))
    assertEquals(false, events.add(42, 100, path))
    assertEquals(true, events.add(43, 100, path))
    assertEquals(true, events.add(42, 100, "/data/user/0/com.example/libbar.so"))
    events.clear()
    assertEquals(true, events.add(42, 100, path))
  }

  @Test
  fun streamsOnlyAppConstructorsAcrossPacketBoundaries() {
    val path = "/data/app/com.example-id/base.apk!/lib/arm64-v8a/libtest.so"
    val first = trace(
      "B|99|dlopen: $path",
      "B|99|calling constructors: /system/lib64/libart.so",
      "B|99|calling constructors: /data/app/com.example-id/base.odex",
      "B|99|calling constructors: $path\n"
    )
    val other = "/data/user/0/com.example/files/libother.so"
    val found = mutableListOf<Triple<Int, Long, String>>()
    readBionicTrace((first + trace("B|77|calling constructors: $other")).inputStream(), onTiming = { _, _, _ -> error("Incomplete") }) { pid, time, name, _ ->
      found += Triple(pid, time, name)
    }
    assertEquals(listOf(Triple(99, 1234567890L, path), Triple(77, 1234567890L, other)), found)
  }

  @Test
  fun timesOuterDlopenAndImmediatelyReportsConstructor() {
    // Honor Zhihu libimagepipeline.so, timestamps relative to 83195 seconds.
    val path = "/data/app/com.zhihu.android-test/lib/arm64/libimagepipeline.so"
    val bytes = trace("B|24926|dlopen: $path", time = 10120000) +
      trace("B|24926|dlopen: $path - loading and linking", time = 10126000) +
      trace("E|", time = 11324000) +
      trace("B|24926|calling constructors: $path", time = 11329000) +
      trace("E|", time = 11330000) +
      trace("E|", time = 11417000)
    val events = mutableListOf<String>()
    readBionicTrace(bytes.inputStream(), onTiming = { pid, constructor, duration ->
      events += "$pid $constructor $duration"
    }) { pid, time, name, tid ->
      assertEquals(path, name)
      events += "$pid $tid $time"
    }
    assertEquals(listOf("24926 456 11329000", "24926 11329000 1297000"), events)
  }

  @Test
  fun separatesThreadsNestedLoadsAndAutomaticDependencies() {
    val bytes = trace("B|42|dlopen: liba.so", time = 1) +
      trace("B|42|dlopen: libb.so", tid = 9, time = 2) +
      trace("B|42|calling constructors: /data/libc.so", "E", time = 3) +
      trace("B|42|calling constructors: /data/liba.so", time = 4) +
      trace("B|42|dlopen: libd.so", time = 5) +
      trace("B|42|calling constructors: /data/libd.so", "E|42", time = 6) +
      trace("B|42|calling constructors: /data/libb.so", "E|", time = 7, tid = 9) +
      trace("E|", "E|", time = 8) +
      trace("E|", time = 9, tid = 9) +
      trace("E|", time = 11)
    val times = mutableListOf<Pair<Long, Long>>()
    val loads = mutableListOf<String>()
    readBionicTrace(bytes.inputStream(), onTiming = { _, time, duration -> times += time to duration }) { _, _, path, _ -> loads += path }
    assertEquals(4, loads.size)
    assertEquals(listOf(6L to 3L, 7L to 7L, 4L to 10L), times)
  }

  @Test
  fun reconstructsOneThreadAcrossOutOfOrderCpuBundles() {
    val path = "/data/app/pkg/lib/arm64/libnesec.so"
    // Pixel 9a, one thread migrated between CPUs 7, 6 and 5.
    val bytes = trace("B|42|dlsym", "E|", time = 192709723) +
      trace("E|", time = 192600510) +
      trace("B|42|calling constructors: $path", time = 192607021) +
      trace("B|42|dlopen: $path", time = 189542242) +
      trace("B|42|dlopen: $path - loading and linking", time = 189544806) +
      trace("E|", time = 207459682) +
      trace("E|", time = 207489549)
    val durations = mutableListOf<Long>()
    readBionicTrace(bytes.inputStream(), onTiming = { _, _, duration -> durations += duration }) { _, _, _, _ -> }
    assertEquals(listOf(17947307L), durations)
  }

  @Test
  fun anEmptyPipeBetweenCpuBundlesDoesNotCloseTheOuterCallEarly() {
    val first = trace("B|42|dlopen: liba.so", time = 1) +
      trace("B|42|calling constructors: /data/liba.so", time = 2) +
      trace("E|", time = 4) + trace("E|", time = 5)
    val second = trace("B|42|dlsym", time = 3) + trace("E|", time = 6)
    val times = mutableListOf<Long>()
    readBionicTrace(SequenceInputStream(first.inputStream(), second.inputStream()), onTiming = { _, _, time -> times += time }) { _, _, _, _ -> }
    assertEquals(listOf(5L), times)
  }

  @Test
  fun continuousInputRetainsCompletedCallsBeforeTheNextBufferWindow() {
    val calls = ByteArrayOutputStream()
    repeat(20) { window ->
      val time = 1L + window * 100_000_000L
      calls.write(trace("B|42|dlopen: liba.so", time = time))
      calls.write(trace("B|42|calling constructors: /data/liba.so", time = time + 1))
      calls.write(trace("E|", "E|", time = time + 2))
      calls.write(trace(*Array(500) { "E|" }, time = time + 3, tid = 900))
    }
    val times = mutableListOf<Long>()
    readBionicTrace(calls.toByteArray().inputStream(), onTiming = { _, _, time -> times += time }) { _, _, _, _ -> }
    assertEquals(List(20) { 2L }, times)
  }

  @Test
  fun skipsAmbiguousMissingAndOutOfOrderMarkers() {
    val begin = trace("B|42|dlopen: liba.so", time = 1)
    val constructor = trace("B|42|calling constructors: /data/liba.so", "E|", time = 5)
    val end = trace("E|", time = 8)
    for (bytes in listOf(
      begin + end,
      begin + constructor,
      begin + constructor + constructor + end,
      begin + constructor + trace("E|", time = 4),
      begin + constructor + trace("E|", time = 8, lost = true),
      begin + constructor + trace("E|55", time = 8),
      trace("B|42|dlopen: /data/other/liba.so", time = 1) + constructor + end
    )) {
      readBionicTrace(bytes.inputStream(), onTiming = { _, _, _ -> error("Unreliable duration") }) { _, _, _, _ -> }
    }
  }

  @Test
  fun skipsLargeFieldsAndOversizedMarkersWithoutLosingTheNextEvent() {
    val path = "/data/libok.so"
    val ignored = message {
      writeByteArray(9, ByteArray(128 * 1024))
      ProtoAdapter.FIXED32.encodeWithTag(this, 10, 12)
      ProtoAdapter.FIXED64.encodeWithTag(this, 11, 34L)
    }
    val bytes = ignored + trace("B|7|calling constructors: /data/" + "a".repeat(4096) + ".so") +
      trace("B|7|calling constructors: $path")
    val found = mutableListOf<String>()
    readBionicTrace(bytes.inputStream(), onTiming = { _, _, _ -> }) { _, _, name, _ -> found += name }
    assertEquals(listOf(path), found)
  }

  @Test
  fun nestedFieldCannotConsumeTheNextPacket() {
    val next = trace("B|7|calling constructors: /data/libok.so")
    for (prefix in listOf(byteArrayOf(10, 2, 10, 1), byteArrayOf(10, 1, 8), byteArrayOf(10, 1, 13), byteArrayOf(0))) {
      assertFailsWith<IOException> {
        readBionicTrace((prefix + next).inputStream(), onTiming = { _, _, _ -> }) { _, _, _, _ -> error("Unexpected load") }
      }
    }
  }

  @Test
  fun rejectsTruncatedTraceWithoutPublishingAPartialLoad() {
    val bytes = trace("B|77|calling constructors: /data/user/0/com.example/files/libother.so")
    assertFailsWith<IOException> {
      readBionicTrace(bytes.inputStream(0, bytes.size - 2), onTiming = { _, _, _ -> error("Incomplete") }) { _, _, _, _ -> error("Partial event") }
    }
  }
}
