package com.absinthe.libchecker.utils.apk

import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtifactRevisionInstrumentedTest {
  @Test
  fun extractedLibraryRetainsFileMetadataAndChecksAccess() {
    val shell = InstrumentationRegistry.getInstrumentation().uiAutomation
    val file = File("/data/local/tmp/lc-revision-${UUID.randomUUID()}.so")
    fun command(command: String) {
      ParcelFileDescriptor.AutoCloseInputStream(shell.executeShellCommand("$command ${file.path}")).use { assertTrue(it.read() == -1) }
    }

    try {
      command("touch")
      command("chmod 644")
      val revision = ArtifactRevision.captureMatching(1L, mapOf(file to 0L))
      assertTrue(revision.isCurrent())
      val expected = ByteArrayOutputStream()
      DataOutputStream(expected).use {
        it.writeInt(1)
        it.writeUTF(file.absolutePath)
        it.writeLong(file.length())
        it.writeLong(file.lastModified())
      }
      val actual = ByteArrayOutputStream()
      DataOutputStream(actual).use(revision::writeTo)
      assertArrayEquals(expected.toByteArray(), actual.toByteArray())

      command("chmod 600")
      assertFalse(revision.isCurrent())
      command("chmod 644")
      assertTrue(revision.isCurrent())
      command("touch -t 202001010000")
      assertFalse(revision.isCurrent())
    } finally {
      command("rm -f")
    }
  }
}
