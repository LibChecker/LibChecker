package com.absinthe.libchecker.domain.app.buildmetadata

import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.fixtures.testDex
import io.github.libchecker.kapk.Dex
import io.github.libchecker.kapk.tryOpen
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class R8BuildMetadataDetectorTest {
  private fun detect(bytes: ByteArray, onFailure: () -> Unit = {}) = runBlocking {
    Dex.tryOpen(bytes).getOrThrow().use { R8BuildMetadataDetector.detect(it, onFailure) }
  }

  @get:Rule
  val temporaryFolder = TemporaryFolder()

  @Test
  fun malformedStringLengthFailsBeforeAllocatingTheDeclaredValue() {
    val data = ByteArray(128)
    ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).apply {
      put(byteArrayOf(100, 101, 120, 10, 48, 51, 53, 0))
      putInt(32, 128)
      putInt(36, 112)
      putInt(40, 0x12345678)
      putInt(52, 124)
      putInt(56, 1)
      putInt(60, 112)
      putInt(104, 12)
      putInt(108, 116)
      putInt(112, 116)
    }
    var length = 1_000_000
    var offset = 116
    do {
      data[offset++] = ((length and 127) or if (length > 127) 128 else 0).toByte()
      length = length ushr 7
    } while (length != 0)
    var failed = false
    val task = FutureTask { detect(data) { failed = true } }
    Thread(task).start()
    assertEquals(emptyList<String>(), task.get(5, TimeUnit.SECONDS))
    assertTrue(failed)
  }

  @Test
  fun longUnrelatedStringsAndOversizedMarkersDoNotHideValidMarkers() {
    val strings = listOf(
      "a".repeat(100_000),
      "~~R8{\"padding\":\"${"x".repeat(20_000)}\",\"version\":\"8.0.1\"}",
      "~~R8{\"version\":\"9.5.28\"}",
      "界".repeat(100_000)
    )
    assertEquals(listOf("9.5.28"), detect(testDex(strings = strings)))
  }

  @Test
  fun readsUnreferencedStringsAcrossDexFilesAndDeduplicates() {
    val apk = temporaryFolder.newFile("markers.apk")
    ZipOutputStream(apk.outputStream()).use { zip ->
      listOf("full", "full", "compatibility").forEachIndexed { index, mode ->
        val marker = "~~R8{\"version\":\"9.5.28\",\"r8-mode\":\"$mode\"}"
        zip.putNextEntry(ZipEntry(if (index == 0) "classes.dex" else "classes${index + 1}.dex"))
        zip.write(testDex(strings = listOf(marker)))
        zip.closeEntry()
      }
    }
    ZipFileCompat(apk).use { zip ->
      assertEquals(listOf("9.5.28 (Full)", "9.5.28 (Compatibility)"), R8BuildMetadataDetector.detect(ZipBuildInput(zip)))
    }
  }

  @Test
  fun prefixSearchKeepsAllMarkersAndHandlesPoolBoundaries() {
    val first = "~~R8{\"version\":\"8.0.1\"}"
    val second = "~~R8{\"version\":\"9.5.28\",\"r8-mode\":\"full\"}"
    val surrounding = listOf("", "ordinary", "~~D8{}", "~~R8", "~~R8Partial{}", "~~R8z", "~~R8|", "~~~")
    for (strings in listOf(emptyList(), surrounding, listOf(first), listOf(second), surrounding + first + second)) {
      val expected = strings.sorted().mapNotNull(R8BuildMetadataDetector::parseMarker).distinct()
      assertEquals(expected, detect(testDex(strings = strings)))
    }
  }

  @Test
  fun acceptsOlderMarkersWithoutModeButRejectsInvalidVersionsAndOtherTools() {
    assertEquals("8.0.1-dev", R8BuildMetadataDetector.parseMarker("~~R8{\"version\":\"8.0.1-dev\"}"))
    listOf(
      "~~D8{\"version\":\"9.5.28\"}",
      "~~R8{broken}",
      "~~R8{\"version\":123}",
      "~~R8{\"version\":\"<b>9.5.28</b>\"}",
      "~~R8{}"
    ).forEach { assertEquals(null, R8BuildMetadataDetector.parseMarker(it)) }
  }
}
