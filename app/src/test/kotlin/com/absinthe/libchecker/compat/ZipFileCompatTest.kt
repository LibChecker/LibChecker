package com.absinthe.libchecker.compat

import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class ZipFileCompatTest {

  @get:Rule
  val temporaryFolder = TemporaryFolder()

  @Test
  fun `looks up an exact entry without enumerating the archive`() {
    val archive = temporaryFolder.newFile("lookup.zip")
    ZipOutputStream(archive.outputStream()).use { zip ->
      repeat(100) { index ->
        zip.putNextEntry(ZipEntry("assets/entry-$index.txt"))
        zip.write("value-$index".toByteArray())
        zip.closeEntry()
      }
    }

    ZipFileCompat(archive).use { zip ->
      val entry = checkNotNull(zip.getEntry("assets/entry-73.txt"))

      assertEquals("value-73", zip.getInputStream(entry).bufferedReader().use { it.readText() })
      assertNull(zip.getEntry("assets/missing.txt"))
    }
  }

  @Test
  fun `falls back to kapk for a ZIP name rejected by the platform decoder`() {
    val archive = temporaryFolder.newFile("legacy-name.zip")
    ZipOutputStream(archive.outputStream(), Charset.forName("ISO-8859-1")).use { zip ->
      zip.putNextEntry(ZipEntry("caf\u00e9.txt"))
      zip.write("fallback content".toByteArray())
      zip.closeEntry()
    }

    assertFailsWith<Exception> { ZipFile(archive).close() }
    ZipFileCompat(archive).use { zip ->
      val entry = zip.getZipEntries().nextElement()
      assertTrue(!zip.supportsStoredReads)
      assertEquals("fallback content", zip.getInputStream(entry).bufferedReader().use { it.readText() })
    }
  }

  @Test
  fun `retains the platform failure when kapk also rejects a corrupt archive`() {
    val archive = temporaryFolder.newFile("corrupt.zip").apply { writeText("not a ZIP") }

    val error = assertFailsWith<Exception> { ZipFileCompat(archive).close() }

    assertEquals(1, error.suppressed.size)
    assertTrue(error.suppressed.single() is java.util.zip.ZipException)
  }

  @Test
  fun `does not fall back to KapkZipFileDelegate when archive is unreadable`() {
    val archive = temporaryFolder.newFile("unreadable.apk").apply {
      writeBytes("not-readable".toByteArray())
    }
    assumeTrue(archive.setReadable(false))
    try {
      val error = assertFailsWith<Exception> {
        ZipFileCompat(archive).close()
      }
      assertTrue(error.suppressed.isEmpty() && error.stackTrace.none { it.className.contains("KapkZipFileDelegate") }, message = "Unreadable files must fail directly without KapkZipFileDelegate fallback: $error (${error.suppressed.toList()})")
    } finally {
      archive.setReadable(true)
    }
  }
}
