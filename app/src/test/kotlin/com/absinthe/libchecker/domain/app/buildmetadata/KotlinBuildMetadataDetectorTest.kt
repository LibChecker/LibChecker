package com.absinthe.libchecker.domain.app.buildmetadata

import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ServiceInfo
import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.fixtures.TestClass
import com.absinthe.libchecker.fixtures.testDex
import com.absinthe.libchecker.utils.dex.MAX_BUFFERED_DEX_BYTES
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Collections
import java.util.zip.Adler32
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class KotlinBuildMetadataDetectorTest {

  @get:Rule
  val temporaryFolder = TemporaryFolder()

  @Test
  fun unavailableHintsKeepDexEvidenceAndReportAnUncacheableRead() {
    val apk = createApk(dexMetadataVersions = listOf(listOf(2, 1, 0)))
    ZipFileCompat(apk).use { zip ->
      var failed = false
      var visits = 0
      val metadata = KotlinComposeEvidenceReader.readKotlinMetadata(
        ZipBuildInput(zip),
        loadInferenceHints = { error("Component lookup failed") },
        onReadFailure = { failed = true },
        onR8Dex = { visits++ }
      )
      assertTrue(failed)
      assertEquals(1, visits)
      assertEquals("2.1.x", metadata.kotlinVersion)
    }
  }

  @Test
  fun sharedR8VisitorReadsEachDexOnceWithAndWithoutToolingMetadata() {
    for (toolingMetadata in listOf(null, TOOLING_METADATA)) {
      val apk = createApk(
        toolingMetadata = toolingMetadata,
        dexMetadataVersions = listOf(listOf(2, 1, 0)),
        secondDexClasses = listOf(DexMetadataFixture("fixture.Other", listOf(2, 1, 0))),
        r8Marker = "~~R8{\"version\":\"9.5.28\",\"r8-mode\":\"full\"}"
      )
      ZipFileCompat(apk).use { zip ->
        val reads = mutableMapOf<String, Int>()
        val countedZip = object : IZipFile by zip {
          override fun getInputStream(entry: ZipEntry) = zip.getInputStream(entry).also {
            if (entry.name.endsWith(".dex")) reads.merge(entry.name, 1, Int::plus)
          }
        }
        val markers = linkedSetOf<String>()
        var visits = 0
        var hintLoads = 0
        val result = KotlinComposeEvidenceReader.readKotlinMetadata(ZipBuildInput(countedZip), loadInferenceHints = {
          hintLoads++
          null
        }, onR8Dex = { dex ->
          visits++
          markers.addAll(R8BuildMetadataDetector.detect(dex))
        })
        assertEquals(if (toolingMetadata == null) 1 else 0, hintLoads)
        assertEquals(if (toolingMetadata == null) "2.1.x" else "2.3.20", result.kotlinVersion)
        assertEquals(setOf("9.5.28 (Full)"), markers)
        assertEquals(2, visits)
        assertEquals(mapOf("classes.dex" to 1, "classes2.dex" to 1), reads)
      }
    }
  }

  @Test
  fun largeDexIsReadOnceAndOnlyRealMarkersAndAnnotationsCount() {
    val negative = largeDex()
    val kotlinText = negative.copyOf().apply { putSignalInsideUnrelatedString(KOTLIN_METADATA_ANNOTATION) }
    val r8Text = negative.copyOf().apply { putSignalInsideUnrelatedString(R8_MARKER_PREFIX) }
    val marker = "~~R8{\"version\":\"9.5.28\"}"
    val genuine = largeDex(marker)
    val annotated = largeDex(fixtures = listOf(DexMetadataFixture("fixture.Annotated", listOf(2, 2, 0))))
    for (compressionMethod in listOf(ZipEntry.STORED, ZipEntry.DEFLATED)) {
      val apk = temporaryFolder.newFile()
      ZipOutputStream(apk.outputStream()).use { output ->
        listOf(negative, kotlinText, r8Text, genuine, annotated).forEachIndexed { index, data ->
          val entry = ZipEntry(if (index == 0) "classes.dex" else "classes${index + 1}.dex").apply {
            method = compressionMethod
            size = data.size.toLong()
            crc = CRC32().apply { update(data) }.value
          }
          output.putNextEntry(entry)
          output.write(data)
          output.closeEntry()
        }
      }
      ZipFileCompat(apk).use { zip ->
        val reads = mutableMapOf<String, Int>()
        val counted = object : IZipFile by zip {
          override fun getInputStream(entry: ZipEntry) = zip.getInputStream(entry).also { reads.merge(entry.name, 1, Int::plus) }
        }
        val markers = mutableListOf<String>()
        val metadata = KotlinBuildMetadataDetector.detect(ZipBuildInput(counted), onR8Dex = { markers += R8BuildMetadataDetector.detect(it) })
        assertEquals("2.2.x", metadata.kotlinVersion)
        assertEquals(listOf("9.5.28"), markers)
        assertEquals(List(5) { 1 }, reads.values.toList())

        reads.clear()
        assertEquals(listOf("9.5.28"), R8BuildMetadataDetector.detect(ZipBuildInput(counted)))
        assertEquals(List(5) { 1 }, reads.values.toList())
        reads.clear()
        assertEquals("2.2.x", KotlinBuildMetadataDetector.detect(ZipBuildInput(counted)).kotlinVersion)
        assertEquals(List(5) { 1 }, reads.values.toList())
      }
    }
  }

  @Test
  fun corruptLargeDexDiscardsPartialKotlinInference() {
    val apk = temporaryFolder.newFile()
    val bad = largeDex().apply {
      ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putInt(52, size)
      updateDexChecksum()
    }
    ZipOutputStream(apk.outputStream()).use { output ->
      output.putNextEntry(ZipEntry("classes.dex"))
      output.write(bad)
      output.closeEntry()
      output.putNextEntry(ZipEntry("classes2.dex"))
      output.write(createDex(listOf(DexMetadataFixture("example.App", listOf(2, 1, 0)))))
      output.closeEntry()
    }
    var failures = 0
    ZipFileCompat(apk).use { zip ->
      assertEquals(null, KotlinBuildMetadataDetector.detect(ZipBuildInput(zip), onReadFailure = { failures++ }).kotlinVersion)
    }
    assertEquals(1, failures)
  }

  @Test
  fun boundedReadChecksDeclaredLengthAndClosesOnCancellation() {
    val data = largeDex()
    val entry = ZipEntry("classes.dex").apply { size = data.size.toLong() }
    var length = data.size
    var opened = 0
    var closed = 0
    var consumed = 0
    val zip = object : IZipFile {
      override fun getZipEntries() = Collections.enumeration(listOf(entry))
      override fun getEntry(name: String) = entry.takeIf { it.name == name }
      override fun getInputStream(entry: ZipEntry) = object : ByteArrayInputStream(data.copyOf(length)) {
        init {
          opened++
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = super.read(buffer, offset, length).also { if (it > 0) consumed += it }

        override fun close() {
          closed++
        }
      }
      override fun close() = error("Borrowed ZIP must stay open")
    }
    assertFailsWith<CancellationException> {
      KotlinBuildMetadataDetector.detect(ZipBuildInput(zip), checkCancelled = {
        if (consumed >= 32 * 1024) throw CancellationException()
      })
    }
    assertTrue(consumed < data.size)
    assertEquals(1, closed)
    for (difference in listOf(-1, 1)) {
      length = data.size + difference
      var failures = 0
      KotlinBuildMetadataDetector.detect(ZipBuildInput(zip), onReadFailure = { failures++ })
      assertEquals(1, failures)
    }
    val previousOpens = opened
    entry.size = MAX_BUFFERED_DEX_BYTES + 1
    var failures = 0
    KotlinBuildMetadataDetector.detect(ZipBuildInput(zip), onReadFailure = { failures++ })
    assertEquals(1, failures)
    assertEquals(previousOpens, opened)
    assertEquals(opened, closed)
  }

  private fun largeDex(marker: String? = null, fixtures: List<DexMetadataFixture> = emptyList()): ByteArray {
    return createDex(fixtures, marker, padding = "A".repeat(1024 * 1024))
  }

  @Test
  fun storedMetadataReadsOnlyRequiredRangesAndVisitsEveryDexOnce() {
    val padding = "A".repeat(4 * 1024 * 1024)
    val negative = createDex(emptyList(), padding = padding).apply { putSignalInsideUnrelatedString(KOTLIN_METADATA_ANNOTATION) }
    val marker = createDex(emptyList(), "~~R8{\"version\":\"9.5.28\"}", padding)
    val annotated = createDex(listOf(DexMetadataFixture("fixture.App", listOf(2, 2, 0))), padding = padding)
    ZipFileCompat(storedApk(negative, marker, annotated)).use { zip ->
      val counted = CountingZip(zip)
      val markers = mutableListOf<List<String>>()
      val result = KotlinBuildMetadataDetector.detect(
        ZipBuildInput(counted),
        onReadFailure = { error("unexpected read failure") },
        onR8Dex = { markers.add(R8BuildMetadataDetector.detect(it, onReadFailure = { error("unexpected R8 failure") })) }
      )
      assertEquals("2.2.x", result.kotlinVersion)
      assertEquals(listOf(emptyList(), listOf("9.5.28"), emptyList()), markers)
      assertTrue(counted.bytes.getValue("classes.dex") < negative.size / 4)
      assertTrue(counted.bytes.getValue("classes2.dex") < marker.size / 4)
      assertTrue(counted.bytes.getValue("classes3.dex") >= annotated.size)
      assertEquals(counted.opened, counted.closed)

      counted.bytes.clear()
      assertEquals(listOf("9.5.28"), R8BuildMetadataDetector.detect(ZipBuildInput(counted)))
      assertEquals(3, counted.bytes.size)
      assertTrue(counted.bytes.values.all { it < padding.length / 4 })
      assertEquals(counted.opened, counted.closed)
    }
  }

  @Test
  fun annotationHitUsesFullReadsForLaterStoredEntries() {
    val padding = "A".repeat(4 * 1024 * 1024)
    val annotated = createDex(listOf(DexMetadataFixture("fixture.App", listOf(2, 2, 0))), padding = padding)
    val other = createDex(emptyList(), "~~R8{\"version\":\"9.5.28\"}", padding + "B".repeat(1024))
    ZipFileCompat(storedApk(annotated, other)).use { zip ->
      val counted = CountingZip(zip)
      val seen = mutableListOf<List<String>>()
      val result = KotlinBuildMetadataDetector.detect(
        ZipBuildInput(counted),
        onReadFailure = { error("unexpected failure") },
        onR8Dex = { seen.add(R8BuildMetadataDetector.detect(it)) }
      )
      assertEquals("2.2.x", result.kotlinVersion)
      assertEquals(listOf(emptyList(), listOf("9.5.28")), seen)
      assertEquals(other.size, counted.bytes["classes2.dex"])
      assertEquals(counted.opened, counted.closed)
    }
  }

  @Test
  fun shortSkipsAndCancellationDoNotLoseStoredMarkersOrLeakStreams() {
    val data = createDex(emptyList(), "~~R8{\"version\":\"9.5.28\"}", "A".repeat(4 * 1024 * 1024))
    ZipFileCompat(storedApk(data)).use { zip ->
      for (maxSkip in listOf(0L, 256L * 1024)) {
        val counted = CountingZip(zip, maxSkip)
        assertEquals(listOf("9.5.28"), R8BuildMetadataDetector.detect(ZipBuildInput(counted), onReadFailure = { error("failed to resume") }))
        val read = counted.bytes.getValue("classes.dex")
        assertTrue(if (maxSkip == 0L) read >= data.size else read < data.size)
        assertEquals(counted.opened, counted.closed)
      }
      // The length probe succeeds, but a later backwards seek reopens a stream without skip.
      val intermittent = CountingZip(zip, failAfterProbe = true)
      var visits = 0
      KotlinBuildMetadataDetector.detect(
        ZipBuildInput(intermittent),
        onReadFailure = { error("unexpected failure") },
        onR8Dex = {
          visits++
          assertEquals(listOf("9.5.28"), R8BuildMetadataDetector.detect(it))
        }
      )
      assertEquals(1, visits)
      assertEquals(intermittent.opened, intermittent.closed)
      val standalone = CountingZip(zip, failAfterProbe = true)
      assertEquals(listOf("9.5.28"), R8BuildMetadataDetector.detect(ZipBuildInput(standalone)))
      assertTrue(standalone.bytes.getValue("classes.dex") >= data.size)
      assertEquals(standalone.opened, standalone.closed)

      val counted = CountingZip(zip)
      assertFailsWith<CancellationException> {
        KotlinBuildMetadataDetector.detect(ZipBuildInput(counted), checkCancelled = {
          if (counted.bytes.isNotEmpty()) throw CancellationException()
        })
      }
      assertTrue(counted.bytes.getValue("classes.dex") < data.size)
      assertEquals(counted.opened, counted.closed)
    }
  }

  @Test
  fun repeatedNamesUseFullReadsAndTruncationDoesNotBecomeAMiss() {
    val data = createDex(emptyList(), padding = "A".repeat(4 * 1024 * 1024))
    ZipFileCompat(storedApk(data)).use { zip ->
      val counted = CountingZip(zip)
      val repeated = object : IZipFile by counted {
        override fun getZipEntries() = Collections.enumeration(List(2) { checkNotNull(zip.getEntry("classes.dex")) })
      }
      var visits = 0
      KotlinBuildMetadataDetector.detect(ZipBuildInput(repeated), onR8Dex = { visits++ })
      assertEquals(2, visits)
      assertTrue(counted.bytes.getValue("classes.dex") >= 2 * data.size)
      assertEquals(counted.opened, counted.closed)

      val truncated = object : IZipFile by zip {
        override fun getInputStream(entry: ZipEntry) = ByteArrayInputStream(data, 0, data.size - 1)
      }
      var failures = 0
      KotlinBuildMetadataDetector.detect(ZipBuildInput(truncated), onReadFailure = { failures++ }, onR8Dex = { visits++ })
      assertEquals(1, failures)
      assertEquals(2, visits)
    }
  }

  @Test
  fun storedDexContainerStillVisitsBothLogicalHeadersInOrder() {
    val data = ByteArray(4 * 1024 * 1024 + 240)
    val bytes = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
    for (at in listOf(0, 120)) {
      "dex\n041\u0000".toByteArray().copyInto(data, at)
      bytes.putInt(at + 32, if (at == 0) 120 else data.size - at).putInt(at + 36, 120)
      bytes.putInt(at + 40, 0x12345678).putInt(at + 112, data.size).putInt(at + 116, at)
    }
    ZipFileCompat(storedApk(data)).use { zip ->
      val offsets = mutableListOf<Long>()
      KotlinBuildMetadataDetector.detect(
        ZipBuildInput(zip),
        onReadFailure = { error("invalid container") },
        onR8Dex = { offsets.add(it.header.headerOffset) }
      )
      assertEquals(listOf(0L, 120L), offsets)
    }
  }

  private fun storedApk(vararg dex: ByteArray): File = temporaryFolder.newFile().apply {
    ZipOutputStream(outputStream()).use { output ->
      dex.forEachIndexed { index, data ->
        val entry = ZipEntry(if (index == 0) "classes.dex" else "classes${index + 1}.dex").apply {
          method = ZipEntry.STORED
          size = data.size.toLong()
          crc = CRC32().apply { update(data) }.value
        }
        output.putNextEntry(entry)
        output.write(data)
        output.closeEntry()
      }
    }
  }

  private class CountingZip(
    private val zip: IZipFile,
    private val maxSkip: Long = Long.MAX_VALUE,
    private val failAfterProbe: Boolean = false
  ) : IZipFile by zip {
    val bytes = mutableMapOf<String, Int>()
    var opened = 0
    var closed = 0

    override fun getInputStream(entry: ZipEntry): InputStream {
      opened++
      return object : FilterInputStream(zip.getInputStream(entry)) {
        override fun read(): Int = super.read().also { if (it != -1) bytes.merge(entry.name, 1, Int::plus) }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = super.read(buffer, offset, length).also {
          if (it > 0) bytes.merge(entry.name, it, Int::plus)
        }

        override fun skip(n: Long): Long = if (failAfterProbe && opened > 1) 0L else super.skip(minOf(maxSkip, n))

        override fun close() {
          super.close()
          closed++
        }
      }
    }
  }

  private fun ByteArray.putSignalInsideUnrelatedString(signal: String) {
    val offset = 32 * 1024 - signal.length / 2
    assertEquals('A'.code.toByte(), this[offset])
    signal.toByteArray().copyInto(this, offset)
    updateDexChecksum()
  }

  private fun ByteArray.updateDexChecksum() {
    val digest = MessageDigest.getInstance("SHA-1").also { it.update(this, 32, size - 32) }.digest()
    digest.copyInto(this, 12)
    val checksum = Adler32().also { it.update(this, 12, size - 12) }.value
    ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putInt(8, checksum.toInt())
  }

  @Test
  fun prefersExactToolingPluginVersionAndKeepsBuildDetails() {
    val apk = createApk(
      toolingMetadata = TOOLING_METADATA,
      dexMetadataVersions = listOf(listOf(1, 9, 0))
    )

    val result = detect(apk)

    assertEquals("2.3.20", result.kotlinVersion)
    assertEquals(KotlinVersionSource.TOOLING_METADATA, result.kotlinVersionSource)
    assertEquals("8.14", result.gradleVersion)
    assertEquals("17", result.javaVersion)
  }

  @Test
  fun packageVersionsPreferToolingOverInferenceAndKeepTheFirstEqualSource() {
    var hintReads = 0
    val versions = PackageBuildVersions({
      hintReads++
      null
    }, {})
    val members = listOf(
      createApk(kotlinModuleVersion = listOf(1, 8, 0)),
      createApk(dexMetadataVersions = listOf(listOf(1, 9, 0))),
      createApk(toolingMetadata = TOOLING_METADATA),
      createApk(toolingMetadata = TOOLING_METADATA.replace("2.3.20", "2.4.0"))
    )
    for (apk in members) {
      ZipFileCompat(apk).use { versions.readKotlin(ZipBuildInput(it)) }
    }
    assertEquals(1, hintReads)
    assertEquals("2.3.20", versions.kotlin.kotlinVersion)
    assertEquals(KotlinVersionSource.TOOLING_METADATA, versions.kotlin.kotlinVersionSource)
  }

  @Test
  fun rejectsApkWideDexVersionWhenMoreThanOneCandidateRemains() {
    val apk = createApk(
      dexMetadataVersions = listOf(
        listOf(1, 9, 0),
        listOf(2, 1, 0),
        listOf(2, 1, 20)
      )
    )

    val result = detect(apk)

    assertEquals(null, result.kotlinVersion)
    assertEquals(null, result.kotlinVersionSource)
  }

  @Test
  fun prefersManifestEntryPointVersionOverBundledLibraryVersions() {
    val apk = createApk(
      dexMetadataClasses = listOf(
        DexMetadataFixture("com.example.app.MainActivity", listOf(2, 0, 0)),
        DexMetadataFixture("com.example.app.Feature", listOf(1, 9, 0)),
        DexMetadataFixture("com.vendor.Library", listOf(1, 7, 0))
      )
    )

    val result = detect(
      apk,
      KotlinVersionInferenceHints(
        packageName = "com.example.app",
        entryPointClassNames = setOf("com.example.app.MainActivity")
      )
    )

    assertEquals("2.0.x", result.kotlinVersion)
    assertEquals(KotlinVersionSource.DEX_ENTRY_POINTS, result.kotlinVersionSource)
  }

  @Test
  fun prefersAppNamespaceEntryPointsOverMergedLibraryComponents() {
    val apk = createApk(
      dexMetadataClasses = listOf(
        DexMetadataFixture("com.example.app.MainActivity", listOf(2, 0, 0)),
        DexMetadataFixture("androidx.startup.InitializationProvider", listOf(1, 7, 0))
      )
    )

    val result = detect(
      apk,
      KotlinVersionInferenceHints(
        packageName = "com.example.app",
        entryPointClassNames = setOf(
          "com.example.app.MainActivity",
          "androidx.startup.InitializationProvider"
        )
      )
    )

    assertEquals("2.0.x", result.kotlinVersion)
    assertEquals(KotlinVersionSource.DEX_ENTRY_POINTS, result.kotlinVersionSource)
  }

  @Test
  fun rejectsManifestEntryPointVersionsWhenMoreThanOneCandidateRemains() {
    val apk = createApk(
      dexMetadataClasses = listOf(
        DexMetadataFixture("com.example.app.MainActivity", listOf(2, 0, 0)),
        DexMetadataFixture("com.example.app.SyncService", listOf(1, 9, 0))
      )
    )

    val result = detect(
      apk,
      KotlinVersionInferenceHints(
        packageName = "com.example.app",
        entryPointClassNames = setOf(
          "com.example.app.MainActivity",
          "com.example.app.SyncService"
        )
      )
    )

    assertEquals(null, result.kotlinVersion)
    assertEquals(null, result.kotlinVersionSource)
  }

  @Test
  fun usesDominantAppNamespaceVersionWhenEntryPointsHaveNoKotlinMetadata() {
    val apk = createApk(
      dexMetadataClasses = listOf(
        DexMetadataFixture("com.example.app.FeatureA", listOf(2, 1, 0)),
        DexMetadataFixture("com.example.app.FeatureB", listOf(2, 1, 0)),
        DexMetadataFixture("com.example.app.FeatureC", listOf(2, 1, 0)),
        DexMetadataFixture("com.example.app.LegacyFeature", listOf(1, 9, 0)),
        DexMetadataFixture("com.vendor.Library", listOf(1, 7, 0))
      )
    )

    val result = detect(
      apk,
      KotlinVersionInferenceHints(
        packageName = "com.example.app",
        entryPointClassNames = setOf("com.example.app.JavaActivity")
      )
    )

    assertEquals("2.1.x", result.kotlinVersion)
    assertEquals(KotlinVersionSource.DEX_APP_NAMESPACE, result.kotlinVersionSource)
  }

  @Test
  fun rejectsAppNamespaceVersionsWhenNoSingleDominantCandidateRemains() {
    val apk = createApk(
      dexMetadataClasses = listOf(
        DexMetadataFixture("com.example.app.FeatureA", listOf(2, 1, 0)),
        DexMetadataFixture("com.example.app.FeatureB", listOf(2, 1, 0)),
        DexMetadataFixture("com.example.app.LegacyA", listOf(1, 9, 0)),
        DexMetadataFixture("com.example.app.LegacyB", listOf(1, 9, 0))
      )
    )

    val result = detect(
      apk,
      KotlinVersionInferenceHints(
        packageName = "com.example.app",
        entryPointClassNames = emptySet()
      )
    )

    assertEquals(null, result.kotlinVersion)
    assertEquals(null, result.kotlinVersionSource)
  }

  @Test
  fun buildsInferenceHintsFromQualifiedAndRelativeManifestEntryPoints() {
    val packageInfo = PackageInfo().apply {
      packageName = "com.example.app"
      applicationInfo = ApplicationInfo().apply { className = ".App" }
      activities = arrayOf(ActivityInfo().apply { name = "com.example.app.MainActivity" })
      services = arrayOf(ServiceInfo().apply { name = "SyncService" })
    }

    val hints = KotlinVersionInferenceHints.from(packageInfo)

    assertEquals("com.example.app", hints.packageName)
    assertEquals(
      setOf(
        "com.example.app.App",
        "com.example.app.MainActivity",
        "com.example.app.SyncService"
      ),
      hints.entryPointClassNames
    )
  }

  @Test
  fun buildsInferenceHintsUsingSeparatelyLoadedComponentPackageInfo() {
    val packageInfo = PackageInfo().apply {
      packageName = "com.example.app"
      applicationInfo = ApplicationInfo()
    }
    val componentPackageInfo = PackageInfo().apply {
      packageName = "com.example.app"
      activities = arrayOf(ActivityInfo().apply { name = ".MainActivity" })
      services = arrayOf(ServiceInfo().apply { name = "SyncService" })
    }

    val hints = KotlinVersionInferenceHints.from(packageInfo, componentPackageInfo)

    assertEquals(
      setOf("com.example.app.MainActivity", "com.example.app.SyncService"),
      hints.entryPointClassNames
    )
  }

  @Test
  fun fallsBackToKotlinModuleMetadataWhenDexAnnotationsAreAbsent() {
    val apk = createApk(kotlinModuleVersion = listOf(2, 0, 0))

    val result = detect(apk)

    assertEquals("2.0.x", result.kotlinVersion)
    assertEquals(KotlinVersionSource.KOTLIN_MODULE, result.kotlinVersionSource)
  }

  @Test
  fun exactMetadataDoesNotLoadComponentsOrDex() {
    val apk = createApk(toolingMetadata = TOOLING_METADATA, dexMetadataVersions = listOf(listOf(1, 9, 0)))
    ZipFileCompat(apk).use { archive ->
      val zip = object : IZipFile by archive {
        override fun getInputStream(entry: ZipEntry) = archive.getInputStream(entry).also {
          check(!entry.name.endsWith(".dex"))
        }
      }
      val result = KotlinBuildMetadataDetector.detect(ZipBuildInput(zip), loadInferenceHints = { error("Unnecessary component lookup") })
      assertEquals("2.3.20", result.kotlinVersion)
    }
  }

  @Test
  fun borrowsArchiveWithoutReopeningApkOrClosingCallerArchive() {
    val apk = createApk(dexMetadataVersions = listOf(listOf(2, 1, 0)))
    ZipFileCompat(apk).use { zip ->
      val result = KotlinBuildMetadataDetector.detect(ZipBuildInput(zip))
      assertEquals("2.1.x", result.kotlinVersion)
      check(zip.getEntry("classes.dex") != null)
    }
  }

  @Test
  fun cancellationInsideDexScanPropagates() {
    val apk = createApk(dexMetadataVersions = listOf(listOf(2, 1, 0)))
    var checks = 0
    ZipFileCompat(apk).use { zip ->
      assertFailsWith<CancellationException> {
        KotlinBuildMetadataDetector.detect(ZipBuildInput(zip), checkCancelled = {
          if (++checks == 3) throw CancellationException("cancel during class scan")
        })
      }
    }
  }

  @Test
  fun missingScopedMetadataFallsBackToUnrelatedClasses() {
    val apk = createApk(dexMetadataVersions = listOf(listOf(1, 9, 0)))
    assertEquals("1.9.x", detect(apk, KotlinVersionInferenceHints("com.example.app", setOf("com.example.app.Main"))).kotlinVersion)
  }

  @Test
  fun appEntryPointInLaterDexOverridesEarlierLibraryEntryPoint() {
    val apk = createApk(
      dexMetadataClasses = listOf(DexMetadataFixture("androidx.startup.Provider", listOf(1, 7, 0))),
      secondDexClasses = listOf(DexMetadataFixture("com.example.app.Main", listOf(2, 1, 0)))
    )
    val result = detect(
      apk,
      KotlinVersionInferenceHints(
        "com.example.app",
        setOf("androidx.startup.Provider", "com.example.app.Main")
      )
    )
    assertEquals("2.1.x", result.kotlinVersion)
    assertEquals(KotlinVersionSource.DEX_ENTRY_POINTS, result.kotlinVersionSource)
  }

  @Test
  fun namespaceLookupExcludesAdjacentNamespaceAndIncludesExactClassName() {
    val apk = createApk(
      dexMetadataClasses = listOf(
        DexMetadataFixture("com.example.app", listOf(2, 1, 0)),
        DexMetadataFixture("com.example.application.Feature", listOf(1, 7, 0))
      )
    )
    assertEquals("2.1.x", detect(apk, KotlinVersionInferenceHints("com.example.app", emptySet())).kotlinVersion)
  }

  private fun detect(
    apk: File,
    inferenceHints: KotlinVersionInferenceHints? = null
  ): KotlinBuildMetadata {
    return ZipFileCompat(apk).use { zip ->
      KotlinBuildMetadataDetector.detect(ZipBuildInput(zip), inferenceHints = inferenceHints)
    }
  }

  private fun createApk(
    toolingMetadata: String? = null,
    dexMetadataVersions: List<List<Int>> = emptyList(),
    dexMetadataClasses: List<DexMetadataFixture> = emptyList(),
    kotlinModuleVersion: List<Int>? = null,
    secondDexClasses: List<DexMetadataFixture> = emptyList(),
    r8Marker: String? = null
  ): File {
    return temporaryFolder.newFile("fixture-${System.nanoTime()}.apk").apply {
      outputStream().use { output ->
        ZipOutputStream(output).use { zip ->
          toolingMetadata?.let { metadata ->
            zip.putNextEntry(ZipEntry("kotlin-tooling-metadata.json"))
            zip.write(metadata.toByteArray())
            zip.closeEntry()
          }
          val dexFixtures = dexMetadataClasses.ifEmpty {
            dexMetadataVersions.mapIndexed { index, version ->
              DexMetadataFixture("fixture.C$index", version)
            }
          }
          if (dexFixtures.isNotEmpty()) {
            zip.putNextEntry(ZipEntry("classes.dex"))
            zip.write(createDex(dexFixtures, r8Marker))
            zip.closeEntry()
          }
          if (secondDexClasses.isNotEmpty()) {
            zip.putNextEntry(ZipEntry("classes2.dex"))
            zip.write(createDex(secondDexClasses, r8Marker))
            zip.closeEntry()
          }
          kotlinModuleVersion?.let { version ->
            zip.putNextEntry(ZipEntry("META-INF/app.kotlin_module"))
            zip.write(createKotlinModuleHeader(version))
            zip.closeEntry()
          }
        }
      }
    }
  }

  private fun createDex(fixtures: List<DexMetadataFixture>, r8Marker: String? = null, padding: String? = null): ByteArray {
    val classes = fixtures.map { fixture ->
      TestClass("L${fixture.className.replace('.', '/')};", metadata = fixture.metadataVersion)
    }
    return testDex(classes, listOfNotNull(r8Marker, padding))
  }

  private data class DexMetadataFixture(
    val className: String,
    val metadataVersion: List<Int>
  )

  private fun createKotlinModuleHeader(version: List<Int>): ByteArray {
    return ByteArrayOutputStream().use { output ->
      DataOutputStream(output).use { data ->
        data.writeInt(version.size)
        version.forEach(data::writeInt)
      }
      output.toByteArray()
    }
  }

  private companion object {
    val TOOLING_METADATA = """
      {
        "buildSystem": "Gradle",
        "buildSystemVersion": "8.14",
        "buildPlugin": "org.jetbrains.kotlin.gradle.plugin.KotlinAndroidPluginWrapper",
        "buildPluginVersion": "2.3.20",
        "projectTargets": [
          {
            "target": "org.jetbrains.kotlin.gradle.plugin.mpp.KotlinAndroidTarget",
            "platformType": "androidJvm",
            "extras": {
              "android": {
                "sourceCompatibility": "17",
                "targetCompatibility": "17"
              }
            }
          }
        ]
      }
    """.trimIndent()
  }
}
