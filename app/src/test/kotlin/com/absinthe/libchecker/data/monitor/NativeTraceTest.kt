package com.absinthe.libchecker.data.monitor

import com.google.protobuf.CodedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class NativeTraceTest {
  private fun message(write: CodedOutputStream.() -> Unit): ByteArray {
    val data = ByteArrayOutputStream()
    CodedOutputStream.newInstance(data).apply(write).flush()
    return data.toByteArray()
  }

  private fun trace(vararg markers: String) = message {
    writeByteArray(
      1,
      message {
        writeUInt64(8, 123)
        writeByteArray(
          1,
          message {
            for (marker in markers) {
              writeByteArray(
                2,
                message {
                  writeUInt32(2, 456) // ftrace records a thread ID. The marker carries the process ID.
                  writeByteArray(3, message { writeString(2, marker) })
                  writeUInt64(1, 1234567890)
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
    readBionicTrace((first + trace("B|77|calling constructors: $other")).inputStream()) { pid, time, name ->
      found += Triple(pid, time, name)
    }
    assertEquals(listOf(Triple(99, 1234L, path), Triple(77, 1234L, other)), found)
  }

  @Test
  fun rejectsTruncatedTraceWithoutPublishingAPartialLoad() {
    val bytes = trace("B|77|calling constructors: /data/user/0/com.example/files/libother.so")
    assertThrows(IOException::class.java) {
      readBionicTrace(bytes.inputStream(0, bytes.size - 2)) { _, _, _ -> error("Partial event") }
    }
  }
}
