package com.absinthe.libchecker.utils

import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinComposeEvidenceReader
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinUsageDetector
import com.absinthe.libchecker.domain.app.buildmetadata.UsageFailure
import com.absinthe.libchecker.domain.app.buildmetadata.UsageSource
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.immutable.ImmutableClassDef
import com.android.tools.smali.dexlib2.immutable.ImmutableDexFile
import com.android.tools.smali.dexlib2.immutable.ImmutableField
import com.android.tools.smali.dexlib2.immutable.value.ImmutableStringEncodedValue
import com.android.tools.smali.dexlib2.writer.pool.DexPool
import java.io.File
import java.io.FilterInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class PackageUtilsKotlinDetectionTest {

  @get:Rule
  val temporaryFolder = TemporaryFolder()

  @Test
  fun reusesDexEntriesForClassAndRuntimeFallbacks() {
    val (first, second) = KOTLIN_RUNTIME_PAIRS.first()
    val apk = createApk(createDex(first, "Lkotlin/OnlyAString;"), createDex(second, type = "Landroidx/compose/Defined;"))
    ZipFileCompat(apk).use { zip ->
      var enumerations = 0
      val opens = mutableListOf<String>()
      val counting = object : IZipFile by zip {
        override fun getZipEntries() = zip.getZipEntries().also { enumerations++ }
        override fun getInputStream(entry: ZipEntry) = zip.getInputStream(entry).also { opens.add(entry.name) }
      }
      val usage = KotlinComposeEvidenceReader.readUsage(counting)
      assertTrue(usage.failures.isEmpty())
      assertEquals(1, enumerations)
      assertEquals(listOf("classes.dex", "classes2.dex"), opens)
      assertEquals(UsageSource.RUNTIME, usage.kotlin)
      assertEquals(UsageSource.CLASS, usage.compose)
    }
  }

  @Test
  fun kotlinClassStopsRuntimeReadsButLaterDexCanStillProveCompose() {
    val tail = "z".repeat(256 * 1024)
    val apk = createApk(createDex(tail, type = "Lkotlin/Example;"), createDex(tail, type = "Landroidx/compose/Example;"))
    ZipFileCompat(apk).use { zip ->
      val reads = mutableMapOf<String, Int>()
      val counting = object : IZipFile by zip {
        override fun getInputStream(entry: ZipEntry) = object : FilterInputStream(zip.getInputStream(entry)) {
          override fun read(buffer: ByteArray, offset: Int, length: Int): Int = super.read(buffer, offset, length).also {
            if (it > 0) reads[entry.name] = reads.getOrDefault(entry.name, 0) + it
          }
        }
      }
      val usage = KotlinComposeEvidenceReader.readUsage(counting)
      assertEquals(UsageSource.CLASS, usage.kotlin)
      assertEquals(UsageSource.CLASS, usage.compose)
      assertTrue(usage.failures.isEmpty())
      assertEquals(2, reads.size)
      assertTrue(reads.values.all { it < 64 * 1024 }, message = reads.toString())
    }
  }

  @Test
  fun laterClassTakesPrecedenceOverRuntimeAndMalformedDexKeepsIndependentEvidence() {
    val (first, second) = KOTLIN_RUNTIME_PAIRS.first()
    val runtime = createDex(first, second)
    val apk = createApk(runtime, createDex(type = "Lkotlin/Example;"))
    ZipFileCompat(apk).use {
      assertEquals(UsageSource.CLASS, KotlinComposeEvidenceReader.readUsage(it).kotlin)
    }
    val damaged = createApk(createDex(first), byteArrayOf(1), createDex(second))
    ZipFileCompat(damaged).use {
      val usage = KotlinComposeEvidenceReader.readUsage(it)
      assertEquals(UsageSource.RUNTIME, usage.kotlin)
      assertEquals(setOf(UsageFailure.READ), usage.failures)
    }
  }

  @Test
  fun malformedUnrelatedStringNeverHidesAClassOrForcesRuntimeEvidence() {
    val dex = createDex("!broken", type = "Lkotlin/Defined;")
    val firstString = ByteBuffer.wrap(dex).order(ByteOrder.LITTLE_ENDIAN).getInt(DEX_HEADER_SIZE)
    assertEquals('!'.code, dex[firstString + 1].toInt())
    dex.fill(0x80.toByte(), firstString, firstString + 5)
    ZipFileCompat(createApk(dex)).use {
      val usage = KotlinComposeEvidenceReader.readUsage(it)
      assertEquals(UsageSource.CLASS, usage.kotlin)
      assertTrue(usage.failures.isEmpty())
    }
  }

  @Test
  fun runtimeFallbackAfterLongStringAndEmptyClassTableKeepsMarkers() {
    val (first, second) = KOTLIN_RUNTIME_PAIRS.first()
    val noClasses = createDex(first).apply { writeIntLe(0x60, 0) }
    for (dex in listOf(noClasses, createDex("!".repeat(1024 * 1024 + 1), first))) {
      ZipFileCompat(createApk(dex, createDex(second))).use {
        val usage = KotlinComposeEvidenceReader.readUsage(it)
        assertEquals(UsageSource.RUNTIME, usage.kotlin)
        assertTrue(usage.failures.isEmpty())
      }
    }
  }

  @Test
  fun keepsClassEvidenceAcrossDamagedDexEntries() {
    val apk = createApk(createDex(type = "Lkotlin/Test;"), byteArrayOf(1), createDex(type = "Landroidx/compose/Test;"))
    ZipFileCompat(apk).use { zip ->
      val usage = KotlinComposeEvidenceReader.readUsage(zip)
      assertTrue(usage.kotlinDetected)
      assertTrue(usage.composeDetected)
      assertTrue(usage.failures.isNotEmpty())
    }
  }

  @Test
  fun composeVersionSkipsOversizedEntryAndReportsItsFailure() {
    val apk = temporaryFolder.newFile()
    ZipOutputStream(apk.outputStream()).use { zip ->
      zip.putNextEntry(ZipEntry("META-INF/androidx.compose.runtime_runtime.version"))
      zip.write(ByteArray(4097) { 65 })
      zip.putNextEntry(ZipEntry("META-INF/androidx.compose.ui_ui.version"))
      zip.write("1.7.0".toByteArray())
    }
    ZipFileCompat(apk).use { zip ->
      var failed = false
      val version = KotlinComposeEvidenceReader.readComposeVersion(zip, onReadFailure = { failed = true })
      assertTrue(failed)
      assertTrue(version?.value == "1.7.0")
      assertFailsWith<CancellationException> {
        KotlinComposeEvidenceReader.readComposeVersion(zip, checkCancelled = { throw CancellationException() })
      }
    }
  }

  @Test
  fun emptyRuntimeVersionAndModuleAreUsageEvidenceWithoutReadingContents() {
    val apk = temporaryFolder.newFile()
    ZipOutputStream(apk.outputStream()).use { zip ->
      zip.putNextEntry(ZipEntry("META-INF/androidx.compose.runtime_runtime.version"))
      zip.putNextEntry(ZipEntry("META-INF/sample.kotlin_module"))
    }
    ZipFileCompat(apk).use { zip ->
      val usage = KotlinComposeEvidenceReader.readUsage(zip)
      assertTrue(usage.kotlinDetected)
      assertTrue(usage.composeDetected)
      assertTrue(zip.getEntry("META-INF/sample.kotlin_module") != null)
      assertFailsWith<CancellationException> {
        KotlinComposeEvidenceReader.readUsage(zip) { throw CancellationException() }
      }
    }
  }

  @Test
  fun detectsKotlinRuntimeMarkersAcrossMultipleDexEntries() {
    val apk = createApk(
      createDex(KOTLIN_RUNTIME_MARKERS[0]),
      createDex(KOTLIN_RUNTIME_MARKERS[1])
    )

    assertTrue(KotlinUsageDetector.hasKotlinRuntimeEvidenceInClassDex(apk))
  }

  @Test
  fun ignoresAStandaloneKotlinLookingString() {
    val apk = createApk(createDex(KOTLIN_RUNTIME_MARKERS[0]))

    assertFalse(KotlinUsageDetector.hasKotlinRuntimeEvidenceInClassDex(apk))
  }

  @Test
  fun detectsEachRuntimePairInOneDexOrAcrossDexFiles() {
    for ((first, second) in KOTLIN_RUNTIME_PAIRS) {
      val fixtures = listOf(
        createApk(createDex(first, second)),
        createApk(createDex(first), createDex(second)),
        createApk(createDex(second), createDex(first))
      )
      for (apk in fixtures) {
        assertTrue(KotlinUsageDetector.hasKotlinRuntimeEvidenceInClassDex(apk), message = first)
      }
    }
  }

  @Test
  fun rejectsSinglePairMembersAndUnrelatedCombinations() {
    val pairMembers = KOTLIN_RUNTIME_PAIRS.flatMap { listOf(it.first, it.second) }
    for (marker in pairMembers) {
      assertFalse(KotlinUsageDetector.hasKotlinRuntimeEvidenceInClassDex(createApk(createDex(marker))), message = marker)
      for (legacyMarker in KOTLIN_RUNTIME_MARKERS) {
        val apk = createApk(createDex(legacyMarker), createDex(marker))
        assertFalse(KotlinUsageDetector.hasKotlinRuntimeEvidenceInClassDex(apk), message = "$legacyMarker + $marker")
      }
    }
    for ((index, firstPair) in KOTLIN_RUNTIME_PAIRS.withIndex()) {
      for (secondPair in KOTLIN_RUNTIME_PAIRS.drop(index + 1)) {
        for (first in listOf(firstPair.first, firstPair.second)) {
          for (second in listOf(secondPair.first, secondPair.second)) {
            val apk = createApk(createDex(first), createDex(second))
            assertFalse(KotlinUsageDetector.hasKotlinRuntimeEvidenceInClassDex(apk), message = "$first + $second")
          }
        }
      }
    }
  }

  @Test
  fun requiresExactRuntimeMessagesIncludingWhitespace() {
    for ((first, second) in KOTLIN_RUNTIME_PAIRS) {
      val nearMatches = buildList {
        add(listOf("prefix$first", second))
        add(listOf(first, "${second}suffix"))
        add(listOf(first, second.uppercase()))
        if (first != first.trim()) add(listOf(first.trim(), second))
      }
      for (markers in nearMatches) {
        val apk = createApk(createDex(*markers.toTypedArray()))
        assertFalse(KotlinUsageDetector.hasKotlinRuntimeEvidenceInClassDex(apk), message = markers.toString())
        ZipFileCompat(apk).use { assertFalse(KotlinComposeEvidenceReader.readUsage(it).kotlinDetected) }
      }
    }
  }

  @Test
  fun stopsBeforeInvalidLaterDexAfterAPairMatches() {
    val (first, second) = KOTLIN_RUNTIME_PAIRS.first()
    val invalidDex = byteArrayOf(0)
    val fixtures = listOf(
      createApk(createDex(first, second), invalidDex),
      createApk(createDex(first), createDex(second), invalidDex)
    )

    for (apk in fixtures) {
      assertTrue(KotlinUsageDetector.hasKotlinRuntimeEvidenceInClassDex(apk))
    }
  }

  @Test
  fun runtimeEvidenceSurvivesAnUnreadableIntermediateDex() {
    val (first, second) = KOTLIN_RUNTIME_PAIRS.first()
    val apk = createApk(createDex(first), byteArrayOf(0), createDex(second))
    ZipFileCompat(apk).use { zip ->
      val result = KotlinComposeEvidenceReader.readUsage(zip)
      assertTrue(result.kotlinDetected)
      assertTrue(UsageFailure.READ in result.failures)
    }
  }

  @Test
  fun propagatesCancellationFromRuntimeScanning() {
    val apk = createApk(createDex(KOTLIN_RUNTIME_PAIRS.first().first))

    ZipFileCompat(apk).use { zip ->
      assertFailsWith<CancellationException> {
        KotlinUsageDetector.hasKotlinRuntimeEvidenceInClassDex(zip) { throw CancellationException() }
      }
    }
  }

  @Test
  fun ignoresMarkersBeyondTheRuntimeFallbackScanBudget() {
    val apk = createApk(createDexWithLateMarkers())
    ZipFileCompat(apk).use { zip ->
      val result = KotlinComposeEvidenceReader.readUsage(zip)
      assertFalse(result.kotlinDetected)
      assertTrue(UsageFailure.BUDGET in result.failures)
    }

    assertFalse(KotlinUsageDetector.hasKotlinRuntimeEvidenceInClassDex(apk))
  }

  private fun createDex(vararg markers: String, type: String = "La;"): ByteArray {
    val dexFile = temporaryFolder.newFile()
    val fields = markers.mapIndexed { index, marker ->
      ImmutableField(
        type,
        "value$index",
        "Ljava/lang/String;",
        STATIC_FINAL_ACCESS_FLAGS,
        ImmutableStringEncodedValue(marker),
        null,
        null
      )
    }
    val classDef = ImmutableClassDef(
      type,
      0x1,
      "Ljava/lang/Object;",
      null,
      null,
      null,
      fields,
      null
    )
    DexPool.writeTo(dexFile.path, ImmutableDexFile(Opcodes.getDefault(), listOf(classDef)))
    return dexFile.readBytes()
  }

  private fun createApk(vararg dexFiles: ByteArray): File {
    return temporaryFolder.newFile().apply {
      outputStream().use { output ->
        ZipOutputStream(output).use { zip ->
          dexFiles.forEachIndexed { index, dex ->
            val name = if (index == 0) "classes.dex" else "classes${index + 1}.dex"
            zip.putNextEntry(ZipEntry(name))
            zip.write(dex)
            zip.closeEntry()
          }
        }
      }
    }
  }

  private fun createDexWithLateMarkers(): ByteArray {
    val firstMarkerOffset = MAX_RUNTIME_FALLBACK_SCAN_BYTES + 1
    val firstMarker = KOTLIN_RUNTIME_MARKERS[0].toByteArray()
    val secondMarker = KOTLIN_RUNTIME_MARKERS[1].toByteArray()
    val secondMarkerOffset = firstMarkerOffset + firstMarker.size + 2
    val dex = ByteArray(secondMarkerOffset + secondMarker.size + 2)
    "dex\n035\u0000".toByteArray().copyInto(dex)
    dex.writeIntLe(FILE_SIZE_OFFSET, dex.size)
    dex.writeIntLe(HEADER_SIZE_OFFSET, DEX_HEADER_SIZE)
    dex.writeIntLe(ENDIAN_TAG_OFFSET, ENDIAN_CONSTANT)
    dex.writeIntLe(STRING_IDS_SIZE_OFFSET, KOTLIN_RUNTIME_MARKERS.size)
    dex.writeIntLe(STRING_IDS_OFFSET_OFFSET, DEX_HEADER_SIZE)
    dex.writeIntLe(DEX_HEADER_SIZE, firstMarkerOffset)
    dex.writeIntLe(DEX_HEADER_SIZE + UINT_SIZE, secondMarkerOffset)
    dex[firstMarkerOffset] = firstMarker.size.toByte()
    firstMarker.copyInto(dex, firstMarkerOffset + 1)
    dex[secondMarkerOffset] = secondMarker.size.toByte()
    secondMarker.copyInto(dex, secondMarkerOffset + 1)
    return dex
  }

  private fun ByteArray.writeIntLe(offset: Int, value: Int) {
    this[offset] = value.toByte()
    this[offset + 1] = (value ushr 8).toByte()
    this[offset + 2] = (value ushr 16).toByte()
    this[offset + 3] = (value ushr 24).toByte()
  }

  private companion object {
    const val STATIC_FINAL_ACCESS_FLAGS = 0x18
    const val DEX_HEADER_SIZE = 0x70
    const val FILE_SIZE_OFFSET = 0x20
    const val HEADER_SIZE_OFFSET = 0x24
    const val ENDIAN_TAG_OFFSET = 0x28
    const val STRING_IDS_SIZE_OFFSET = 0x38
    const val STRING_IDS_OFFSET_OFFSET = 0x3c
    const val ENDIAN_CONSTANT = 0x12345678
    const val UINT_SIZE = 4
    const val MAX_RUNTIME_FALLBACK_SCAN_BYTES = 32 * 1024 * 1024
    val KOTLIN_RUNTIME_MARKERS = listOf(
      "kotlin.jvm.functions.Function1",
      "kotlin.coroutines.jvm.internal.BaseContinuationImpl"
    )
    val KOTLIN_RUNTIME_PAIRS = listOf(
      " (Kotlin reflection is not available)" to "kotlin.reflect.jvm.internal.ReflectionFactoryImpl",
      "Parameter specified as non-null is null: method " to "Operation is not supported for read-only collection",
      "call to 'resume' before 'invoke' with coroutine" to "This continuation is already complete"
    )
  }
}
