package com.absinthe.libchecker.data.rules

import com.absinthe.libchecker.data.rules.RuleBundleStore.Companion.sha256
import com.absinthe.libchecker.database.RulesRepository
import com.absinthe.libchecker.domain.rules.RuleBundleArtifact
import com.absinthe.libchecker.domain.rules.RuleBundleManifest
import com.absinthe.libchecker.domain.rules.RuleBundleMetadata
import com.absinthe.libchecker.utils.JsonUtil
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class RuleBundleStoreTest {
  @get:Rule val temporary = TemporaryFolder()

  @Test fun usesCanonicalLowercaseSha256() {
    val file = temporary.newFile("digest.txt").apply { writeText("abc") }
    assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", file.sha256())
  }

  @Test fun publishedBundleOwnsExactlyOneDatabaseAndMetadata() {
    ZipFile(File(requireNotNull(System.getProperty("rulesBundleAar")))).use { aar ->
      val entries = aar.entries().asSequence().filter { !it.isDirectory && it.name.startsWith("assets/lcrules/") }
      assertEquals(listOf("assets/lcrules/v5/metadata.json", "assets/lcrules/v5/rules.db"), entries.map { it.name }.sorted().toList())
    }
  }

  private val archive: File by lazy {
    temporary.newFile("android-v5.zip").also { archive ->
      ZipFile(File(requireNotNull(System.getProperty("rulesBundleAar")))).use { aar ->
        ZipOutputStream(archive.outputStream()).use { output ->
          listOf("rules.db", "metadata.json").forEach { name ->
            output.putNextEntry(ZipEntry(name))
            aar.getInputStream(aar.getEntry("assets/lcrules/v5/$name")).use { it.copyTo(output) }
            output.closeEntry()
          }
        }
      }
    }
  }

  private fun manifest(): RuleBundleManifest {
    val metadata = ZipFile(archive).use { zip ->
      zip.getInputStream(zip.getEntry("metadata.json")).bufferedReader().use { JsonUtil.json.decodeFromString<RuleBundleMetadata>(it.readText()) }
    }
    return RuleBundleManifest(
      metadata.schemaVersion,
      metadata.dataVersion,
      metadata.sourceRevision,
      metadata.compilerRevision,
      metadata.contentSha256,
      metadata.ruleCount,
      metadata.minimumReader,
      mapOf("android" to RuleBundleArtifact("releases/${metadata.dataVersion}/android-v5.zip", archive.sha256(), archive.length(), 5, 5))
    )
  }
  private fun store() = RuleBundleStore(
    temporary.root,
    validateDatabase = { require(it.length() > 0) },
    readPointer = File::readBytes,
    writePointer = { file, bytes -> file.writeBytes(bytes) }
  )

  @Test fun installsArchiveFromPublishedAarDataAndDetectsTampering() {
    val store = store()
    val expected = manifest()
    val installed = store.install(expected, archive)
    assertEquals(expected.ruleCount, installed.manifest.ruleCount)
    assertEquals(expected.dataVersion, store.candidates().single().manifest.dataVersion)
    store.validateInstalled(installed)
    val databaseDigest = installed.database.sha256()
    RandomAccessFile(installed.database, "rw").use {
      // Damage the schema B-tree page type while keeping the SQLite file header intact.
      it.seek(100)
      it.writeByte(0)
    }
    assertFailsWith<IllegalArgumentException> { store.validateInstalled(installed) }
    val repaired = store.install(expected, File(installed.directory, "archive.zip"), activate = false, repairExisting = true)
    store.validateInstalled(repaired)
    assertEquals(databaseDigest, repaired.database.sha256())
    assertEquals(expected.dataVersion, store.candidates().single().manifest.dataVersion)
  }

  @Test fun metadataSizeLimitPreservesCurrentAndCleansFailedStaging() {
    val store = store()
    var expected = manifest()
    var current = store.install(expected, archive)
    for (size in listOf(64 * 1024, 64 * 1024 + 1)) {
      expected = expected.copy(dataVersion = expected.dataVersion + 1)
      val candidate = temporary.newFile("metadata-$size.zip")
      ZipOutputStream(candidate.outputStream()).use { output ->
        ZipFile(archive).use { input ->
          output.putNextEntry(ZipEntry("rules.db"))
          input.getInputStream(input.getEntry("rules.db")).use { it.copyTo(output) }
          output.closeEntry()
        }
        output.putNextEntry(ZipEntry("metadata.json"))
        output.write(JsonUtil.json.encodeToString(expected.metadata).padEnd(size, ' ').toByteArray())
        output.closeEntry()
      }
      expected = expected.copy(
        artifacts = mapOf(
          "android" to expected.artifacts.getValue("android").copy(
            path = "releases/${expected.dataVersion}/android-v5.zip",
            sha256 = candidate.sha256(),
            size = candidate.length()
          )
        )
      )
      if (size == 64 * 1024) {
        current = store.install(expected, candidate)
      } else {
        val failure = assertFailsWith<IllegalArgumentException> { store.install(expected, candidate) }
        assertEquals("Rule archive exceeds extraction limits", failure.message)
      }
      assertEquals(current.manifest, store.candidates().first().manifest)
      assertTrue(!File(temporary.root, "staging").exists())
      store.validateInstalled(current)
    }
  }

  @Test fun removesOnlyRetiredDatabaseFilesAndVersionMarkers() {
    val noBackup = temporary.newFolder("no_backup")
    val files = temporary.newFolder("files")
    val db = temporary.newFile("lcrules_database")
    val old = File(noBackup, "lcrules/rules-v44.db").apply {
      parentFile!!.mkdirs()
      writeText("old")
    }
    val marker = File(files, "lcrules/version/999999").apply {
      parentFile!!.mkdirs()
      writeText("")
    }
    val unrelated = File(noBackup, "lcrules/keep.txt").apply { writeText("keep") }
    val current = File(noBackup, "rules-v5/current").apply {
      parentFile!!.mkdirs()
      writeText("keep")
    }
    RulesRepository.pruneLegacyRules(noBackup, files, db)
    assertTrue(!old.exists() && !marker.exists() && !db.exists())
    assertTrue(unrelated.exists() && current.exists())
  }

  @Test fun retainsPreviousAndRejectsBackwardVersions() {
    val store = store()
    val original = manifest()
    store.install(original, archive)
    val (next, nextArchive) = nextRelease(original)
    store.install(next, nextArchive)
    assertEquals(listOf(next.dataVersion, original.dataVersion), store.candidates().map { it.manifest.dataVersion })
    assertFailsWith<IllegalArgumentException> { store.install(original, archive) }
    val current = store.candidates().first()
    File(current.directory, "rules.db").appendText("corrupt")
    assertFailsWith<IllegalArgumentException> { store.validateInstalled(current) }
    store.validateInstalled(store.candidates().last())
  }

  @Test fun pointerWriteFailureKeepsTheOldSelection() {
    val original = manifest()
    store().install(original, archive)
    val (next, nextArchive) = nextRelease(original)
    val failing = RuleBundleStore(
      temporary.root,
      validateDatabase = { },
      readPointer = File::readBytes,
      writePointer = { file, bytes -> if (file.name == "current") error("injected pointer failure") else file.writeBytes(bytes) }
    )
    assertFailsWith<IllegalStateException> { failing.install(next, nextArchive) }
    assertEquals(original.dataVersion, store().candidates().first().manifest.dataVersion)
  }

  @Test fun silentCurrentWriteFailureRestoresBothPointers() {
    val original = manifest()
    store().install(original, archive)
    val (next, nextArchive) = nextRelease(original)
    val failing = RuleBundleStore(
      temporary.root,
      validateDatabase = { },
      readPointer = File::readBytes,
      writePointer = { file, bytes -> if (file.name != "current") file.writeBytes(bytes) }
    )
    assertFailsWith<IllegalStateException> { failing.install(next, nextArchive) }
    assertEquals(original.dataVersion, store().candidates().single().manifest.dataVersion)
    assertTrue(!File(temporary.root, "previous").exists())
  }

  @Test fun failedReadAfterCurrentReplacementRestoresOldSelection() {
    val original = manifest()
    store().install(original, archive)
    val (next, nextArchive) = nextRelease(original)
    var failRead = false
    val failing = RuleBundleStore(
      temporary.root,
      validateDatabase = { },
      readPointer = { file ->
        if (failRead && file.name == "current") {
          failRead = false
          error("injected read failure")
        }
        file.readBytes()
      },
      writePointer = { file, bytes ->
        file.writeBytes(bytes)
        failRead = bytes.decodeToString() == next.androidArtifact().sha256
      }
    )
    assertFailsWith<IllegalStateException> { failing.install(next, nextArchive) }
    assertEquals(original.dataVersion, store().candidates().single().manifest.dataVersion)
    assertTrue(!File(temporary.root, "previous").exists())
  }

  @Test fun prunesObsoleteFullPreviewButKeepsValidCurrentPreviousAndBundled() {
    val store = store()
    val original = manifest()
    val bundled = store.install(original, archive, activate = false)
    val (next, nextArchive) = nextRelease(original)
    val current = store.install(next, nextArchive)
    val obsolete = File(temporary.root, "a".repeat(64)).apply { mkdir() }
    File(obsolete, "details").mkdir()
    File(obsolete, "manifest.json").writeText(
      JsonUtil.json.encodeToString(
        original.copy(artifacts = original.artifacts + ("android" to original.androidArtifact().copy(sha256 = obsolete.name)))
      )
    )
    File(temporary.root, "previous").writeText(obsolete.name)
    store.pruneUnreferenced(setOf(bundled.directory))
    assertTrue(!obsolete.exists())
    assertTrue(current.database.exists())
    assertTrue(bundled.database.exists())
    File(temporary.root, "previous").writeText(bundled.directory.name)
    store.pruneUnreferenced(emptySet())
    assertTrue(bundled.database.exists())
    store.pruneUnreferenced(emptySet(), original.dataVersion)
    assertTrue(!bundled.directory.exists())
    assertTrue(current.database.exists())
  }

  @Test fun unreadableManifestDoesNotActivateOrDeletePointedArchive() {
    val store = store()
    val installed = store.install(manifest(), archive)
    val file = File(installed.directory, "manifest.json")
    val original = file.readText()
    file.writeText("""{"schemaVersion":6}""")
    assertTrue(store.candidates().isEmpty())
    store.pruneUnreferenced(emptySet())
    assertTrue(File(installed.directory, "archive.zip").isFile)
    file.writeText(original)
    store.validateInstalled(store.candidates().single())

    File(installed.directory, "archive.zip").appendText("damaged")
    store.pruneUnreferenced(emptySet())
    assertTrue(!installed.directory.exists())
  }

  @Test fun rejectsFullContentArchiveEvenWithValidChecksum() {
    val fullArchive = temporary.newFile("full.zip")
    ZipOutputStream(fullArchive.outputStream()).use { output ->
      ZipFile(archive).use { input ->
        input.entries().asSequence().forEach { entry ->
          output.putNextEntry(ZipEntry(entry.name))
          input.getInputStream(entry).use { it.copyTo(output) }
          output.closeEntry()
        }
      }
      output.putNextEntry(ZipEntry("details/preview.json"))
      output.write("{}".toByteArray())
      output.closeEntry()
    }
    val original = manifest()
    val full = original.copy(artifacts = original.artifacts + ("android" to original.androidArtifact().copy(sha256 = fullArchive.sha256(), size = fullArchive.length())))
    assertFailsWith<IllegalArgumentException> { store().install(full, fullArchive) }
  }

  private fun nextRelease(original: RuleBundleManifest): Pair<RuleBundleManifest, File> {
    val next = original.copy(dataVersion = original.dataVersion + 1)
    val nextArchive = temporary.newFile("next.zip")
    ZipOutputStream(nextArchive.outputStream()).use { output ->
      ZipFile(archive).use { input ->
        input.entries().asSequence().forEach { entry ->
          output.putNextEntry(ZipEntry(entry.name))
          if (entry.name == "metadata.json") {
            output.write(JsonUtil.json.encodeToString(next.metadata).toByteArray())
          } else {
            input.getInputStream(entry).use { it.copyTo(output) }
          }
          output.closeEntry()
        }
      }
    }
    return next.copy(
      artifacts = next.artifacts + (
        "android" to next.artifacts.getValue("android").copy(
          path = "releases/${next.dataVersion}/android-v5.zip",
          sha256 = nextArchive.sha256(),
          size = nextArchive.length()
        )
        )
    ) to nextArchive
  }

  @Test fun badChecksumDoesNotReplaceCurrentAndTraversalIsRejected() {
    val store = store()
    val expected = manifest()
    store.install(expected, archive)
    val bad = temporary.newFile("bad.zip")
    ZipOutputStream(bad.outputStream()).use { zip ->
      zip.putNextEntry(ZipEntry("../outside"))
      zip.write(byteArrayOf(1))
      zip.closeEntry()
    }
    assertFailsWith<IllegalArgumentException> { store.install(expected, bad) }
    assertEquals(expected.dataVersion, store.candidates().single().manifest.dataVersion)
    listOf("../outside", "/rules.db", "icons/../../outside.svg", "details/x.json", "rules.db-wal").forEach {
      assertTrue(!RuleBundleStore.allowedPath(it))
    }
  }
}
