package com.absinthe.libchecker.utils.apk

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ArtifactRevisionTest {
  @get:Rule
  val folder = TemporaryFolder()

  @Test
  fun detectsChangesEvenWhenLengthAndTimestampSumIsStable() {
    val apk = folder.newFile()
    val modified = apk.lastModified()
    val before = ArtifactRevision.capture(1L, listOf(apk))
    apk.writeBytes(ByteArray(2000))
    check(apk.setLastModified(modified - 2000))
    assertNotEquals(before, ArtifactRevision.capture(1L, listOf(apk)))
    assertFalse(before.isCurrent())
  }

  @Test
  fun matchingRevisionTracksOnlyReadableRegularFilesOfExpectedSize() {
    val library = folder.newFile().apply { writeText("elf") }
    val wrongSize = folder.newFile()
    val missing = folder.root.resolve("missing.so")
    val revision = ArtifactRevision.captureMatching(
      1L,
      mapOf(library to 3L, wrongSize to 5L, missing to 0L, folder.root to folder.root.length())
    )
    val selected = mutableMapOf<java.io.File, Long>()
    revision.forEachFile { file, size -> selected[file] = size }
    assertTrue(selected == mapOf(library to 3L))
    wrongSize.writeText("other")
    assertTrue(revision.isCurrent())
    check(library.delete())
    assertFalse(revision.isCurrent())
  }

  @Test
  fun missingOptionalProbeInvalidatesWhenFileAppears() {
    val split = folder.root.resolve("split.apk")
    val before = ArtifactRevision.capture(1L, listOf(split))
    assertFalse(before.isCurrent())
    assertTrue(before.isCurrent(requireReadable = false))
    split.writeText("available")
    assertFalse(before.isCurrent(requireReadable = false))
  }
}
