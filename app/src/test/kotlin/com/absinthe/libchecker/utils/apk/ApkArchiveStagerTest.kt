package com.absinthe.libchecker.utils.apk

import com.absinthe.libchecker.compat.ZipFileCompat
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ApkArchiveStagerTest {

  @get:Rule
  val temporaryFolder = TemporaryFolder()

  @Test
  fun `different source archives use isolated staging directories`() {
    val cache = temporaryFolder.newFolder("cache")
    val first = createArchive("应用😀.apks", mapOf("base.apk" to "one"))
    val second = createArchive("second.apks", mapOf("base.apk" to "two"))

    val firstFile = stage(first, cache).single()
    val secondFile = stage(second, cache).single()

    val legacyKey = MessageDigest.getInstance("SHA-256")
      .digest("${first.canonicalPath}\u0000${first.length()}\u0000${first.lastModified()}".toByteArray())
      .take(16)
      .joinToString("") { "%02x".format(it) }
    assertEquals(legacyKey, firstFile.parentFile!!.name)
    assertNotEquals(firstFile.parentFile, secondFile.parentFile)
    assertEquals("one", firstFile.readText())
    assertEquals("two", secondFile.readText())
  }

  @Test
  fun `cleanup preserves imports and staged files through the last reader`() = runBlocking {
    val root = temporaryFolder.newFolder("imports")
    val cache = temporaryFolder.newFolder("splits")
    val archive = ApkArchiveCache.createImport(root)
    createArchive("original.apks", mapOf("base.apk" to "one")).copyTo(archive)
    val split = stage(archive, cache).single()
    val first = ApkArchiveCache.retain(archive)
    val last = ApkArchiveCache.retain(archive)
    val other = createArchive("other.apks", mapOf("base.apk" to "two"))
    try {
      assertTrue(split.parentFile!!.setLastModified(1000))
      ApkArchiveCache.releaseOwner(archive)
      ApkArchiveCache.releaseOwner(archive)
      first.close()
      first.close()
      ApkArchiveCache.removeOrphanImports(root)
      stage(other, cache)
      assertTrue(archive.isFile)
      assertEquals("one", split.readText())
    } finally {
      first.close()
      last.close()
    }
    withTimeout(5000) {
      while (archive.parentFile!!.exists()) delay(10)
    }
    assertFalse(split.exists())
    assertThrows(IllegalStateException::class.java) { ApkArchiveCache.retain(archive) }
    Unit
  }

  @Test
  fun `releasing one import removes only its declared files`() {
    val imports = temporaryFolder.newFolder("imports")
    val cache = temporaryFolder.newFolder("splits")
    val source = createArchive("source.apks", mapOf("base.apk" to "base"))
    val first = source.copyTo(ApkArchiveCache.createImport(imports))
    val second = source.copyTo(ApkArchiveCache.createImport(imports))
    try {
      val released = stage(first, cache).single()
      val retained = stage(second, cache).single()
      val sibling = File(released.parentFile, "unrelated.apk").apply { writeText("keep") }
      ApkArchiveCache.releaseOwner(first, synchronous = true)
      assertFalse(released.exists())
      assertEquals("keep", sibling.readText())
      assertEquals("base", retained.readText())
    } finally {
      ApkArchiveCache.releaseOwner(first, synchronous = true)
      ApkArchiveCache.releaseOwner(second, synchronous = true)
    }
  }

  @Test
  fun `restaging a missing member leaves surviving active files in place`() {
    val cache = temporaryFolder.newFolder("splits")
    val archive = ApkArchiveCache.createImport(temporaryFolder.newFolder("imports"))
    createArchive("original.apks", mapOf("base.apk" to "one", "split.apk" to "two")).copyTo(archive)
    try {
      val files = stage(archive, cache)
      assertTrue(files.first().setLastModified(1000))
      assertTrue(files.last().delete())
      assertEquals(files, stage(archive, cache))
      assertEquals(1000L, files.first().lastModified())
      assertEquals("two", files.last().readText())
    } finally {
      ApkArchiveCache.releaseOwner(archive, synchronous = true)
    }
  }

  @Test
  fun `home cleanup removes only orphan import files`() {
    val root = temporaryFolder.newFolder("imports")
    val active = ApkArchiveCache.createImport(root)
    val orphan = File(root, "apk-${UUID.randomUUID()}").apply { mkdir() }
    val imported = File(orphan, active.name).apply { writeText("orphan") }
    val sibling = File(orphan, "unrelated").apply { writeText("keep") }
    val unrelated = File(root, "apk-other").apply { mkdir() }
    val unrelatedFile = File(unrelated, active.name).apply { writeText("keep") }
    try {
      active.writeText("active")
      ApkArchiveCache.removeOrphanImports(root)
      assertFalse(imported.exists())
      assertTrue(sibling.isFile)
      assertTrue(unrelatedFile.isFile)
      assertTrue(active.isFile)
    } finally {
      ApkArchiveCache.releaseOwner(active, synchronous = true)
    }
    assertFalse(active.parentFile!!.exists())
  }

  @Test
  fun `only the parser with a matching normalized base can create a staging directory`() {
    val cache = File(temporaryFolder.root, "no-output")
    val archive = createArchive("fixture.xapk", mapOf("dir/app.apk" to "main", "split.apk" to "feature"))
    ZipFileCompat(archive).use { zip ->
      val entries = zip.getZipEntries().asSequence().map { it to it.name }.toList()
      assertThrows(IllegalArgumentException::class.java) {
        ApkArchiveStager.stage(archive, cache, zip, entries, requiredBase = "base.apk")
      }
      assertFalse(cache.exists())
      val staged = ApkArchiveStager.stage(archive, cache, zip, entries, requiredBase = "app.apk")
      assertEquals(listOf("main", "feature"), staged.map { it.readText() })
    }
  }

  @Test
  fun `rejects entries that collapse to the same filename`() {
    val cache = temporaryFolder.newFolder("cache")
    val archive = createArchive(
      "duplicate.apks",
      linkedMapOf("first/base.apk" to "one", "second/base.apk" to "two")
    )

    assertThrows(IllegalArgumentException::class.java) {
      stage(archive, cache)
    }
  }

  @Test
  fun `rejects declared entry and total limits and cleans failed staging`() {
    val archive = createArchive("limits.apks", mapOf("base.apk" to "data"))
    val cache = temporaryFolder.newFolder("limits-cache")
    ZipFileCompat(archive).use { zip ->
      for (sizes in listOf(listOf(4L * 1024 * 1024 * 1024 + 1), List(3) { 4L * 1024 * 1024 * 1024 })) {
        val entries = sizes.mapIndexed { index, size ->
          ZipEntry("base.apk").apply { this.size = size } to "$index.apk"
        }
        assertThrows(IllegalArgumentException::class.java) { ApkArchiveStager.stage(archive, cache, zip, entries) }
        assertTrue(cache.listFiles().orEmpty().isEmpty())
      }
      val mismatched = ZipEntry("base.apk").apply { size = 5 }
      assertThrows(IllegalStateException::class.java) {
        ApkArchiveStager.stage(archive, cache, zip, listOf(mismatched to "base.apk"))
      }
      assertFalse(cache.walkTopDown().any { it.name.endsWith(".tmp") || it.name == "base.apk" })
    }
  }

  private fun stage(archive: File, cache: File): List<File> {
    return ZipFileCompat(archive).use { zip ->
      val entries = zip.getZipEntries().asSequence().map { it to it.name }.toList()
      ApkArchiveStager.stage(archive, cache, zip, entries)
    }
  }

  private fun createArchive(name: String, entries: Map<String, String>): File {
    val archive = temporaryFolder.newFile(name)
    ZipOutputStream(archive.outputStream()).use { zip ->
      entries.forEach { (entryName, value) ->
        zip.putNextEntry(ZipEntry(entryName))
        zip.write(value.toByteArray())
        zip.closeEntry()
      }
    }
    return archive
  }
}
