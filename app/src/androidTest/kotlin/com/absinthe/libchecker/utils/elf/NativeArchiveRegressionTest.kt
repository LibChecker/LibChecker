package com.absinthe.libchecker.utils.elf

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.annotation.ET_NOT_ELF
import com.absinthe.libchecker.constant.Constants.ARMV7
import com.absinthe.libchecker.constant.Constants.ARMV8
import com.absinthe.libchecker.constant.Constants.X86
import com.absinthe.libchecker.data.statistics.AndroidPageSizeChartSource
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.statistics.chart.usecase.alignmentGroups
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer.is16KBAligned
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.koin.core.context.GlobalContext

class NativeArchiveRegressionTest {
  @get:Rule
  val temporary = TemporaryFolder(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)

  @Test
  fun findsLastLibraryAfterLargeAssetsAndZip64EntryCount() {
    val archive = temporary.newFile("large.apk")
    ZipOutputStream(archive.outputStream().buffered()).use { zip ->
      zip.putNextEntry(ZipEntry("assets/model"))
      val block = ByteArray(64 * 1024)
      repeat(4096) { zip.write(block) }
      zip.setLevel(0)
      repeat(65536) { index ->
        zip.putNextEntry(ZipEntry("assets/$index"))
      }
      zip.putNextEntry(ZipEntry("lib/arm64-v8a/liblast.so"))
      zip.write(elf(true, 16384))
    }
    val libraries = NativeLibraryAnalyzer.getSourceLibs(packageInfo(archive), parseElf = true)
    val last = libraries.getValue("arm64-v8a").single()
    assertEquals("liblast.so", last.name)
    assertEquals(16384, last.elfInfo.pageSize)
  }

  @Test
  fun archiveDiscoversFeatureAbisAlongsideBaseAndIgnoresDamagedOrMisnamedSplits() {
    val base = apk("base.apk", "lib/armeabi-v7a/libbase.so" to elf(false, 4096))
    val broken = temporary.newFile("damaged.apk").apply { writeText("truncated") }
    val feature = apk("feature.apk", "lib/arm64-v8a/libfeature.so" to elf(true, 16384))
    val resources = apk("split_config.x86.apk", "assets/readme" to byteArrayOf(1))
    val info = packageInfo(base, broken, resources, feature)
    assertEquals(setOf(ARMV7, ARMV8), NativeLibraryAnalyzer.getAbiSet(base, info, isApk = true, ignoreArch = true))
  }

  @Test
  fun archiveCanDisplayAnAbiUnsupportedByTheHost() {
    val base = apk("base.apk", "lib/x86/libsample.so" to elf(false, 4096))
    assertEquals(X86, NativeLibraryAnalyzer.getAbi(packageInfo(base), isApk = true))
  }

  @Test
  fun splitLibrariesKeepAbiAndUseSmallestLoadAlignment() {
    val base = apk("base.apk", "lib/armeabi-v7a/libsample.so" to elf(false, 4096))
    val split = apk("split_arm64.apk", "lib/arm64-v8a/libsample.so" to elf(true, 65536, 16384))
    val info = packageInfo(base, split)
    val libraries = NativeLibraryAnalyzer.getSourceLibs(info, parseElf = true)
    val arm = libraries.getValue("armeabi-v7a")
    val arm64 = libraries.getValue("arm64-v8a")
    assertEquals(4096, arm.single().elfInfo.pageSize)
    assertEquals(16384, arm64.single().elfInfo.pageSize)
    assertFalse(info.is16KBAligned(arm))
    assertTrue(info.is16KBAligned(arm64))
  }

  @Test
  fun damagedLibraryDoesNotHideValidSiblingOrCountAsAlignedOnItsOwn() {
    val valid = elf(true, 16384, 4096)
    val base = apk(
      "base.apk",
      "lib/arm64-v8a/libbroken.so" to valid.copyOf(6),
      "lib/arm64-v8a/libvalid.so" to valid
    )
    val info = packageInfo(base)
    val libraries = NativeLibraryAnalyzer.getSourceLibs(info, parseElf = true).getValue("arm64-v8a").associateBy { it.name }
    val broken = libraries.getValue("libbroken.so")
    assertEquals(ET_NOT_ELF, broken.elfInfo.elfType)
    assertFalse(info.is16KBAligned(listOf(broken)))
    assertEquals(4096, libraries.getValue("libvalid.so").elfInfo.pageSize)
  }

  @Test
  fun declaredAlignmentOutsideTheFileCannotCertify16KbSupport() = runBlocking {
    val damaged = elf(true, 16384)
    ByteBuffer.wrap(damaged).order(ByteOrder.LITTLE_ENDIAN).putLong(64 + 32, 4096)
    val info = packageInfo(apk("partial.apk", "lib/arm64-v8a/libpartial.so" to damaged))
    var incomplete = false
    val libs = NativeLibraryAnalyzer.getSourceLibs(info, parseElf = true, onIncomplete = { incomplete = true })
    assertEquals(16384, libs.getValue("arm64-v8a").single().elfInfo.pageSize)
    assertTrue(incomplete)

    val repository = object : InstalledAppRepository by GlobalContext.get().get<InstalledAppRepository>() {
      override fun getApplicationMap(forceUpdate: Boolean) = mapOf(info.packageName to info)
    }
    val item = LCItem(info.packageName, "test", "1", 1, 0, 0, false, ARMV8.toShort(), 0, 35, 0)
    val result = AndroidPageSizeChartSource(repository).alignmentGroups(listOf(item), showSystemApps = true) {}
    assertTrue(result.support16KB.isEmpty())
  }

  @Test
  fun chartRetriesBrokenArchiveAndInvalidatesSuccessfulRead() = runBlocking {
    val library = "lib/arm64-v8a/libsample.so"
    val valid = apk("valid.apk", library to elf(true, 16384)).readBytes()
    val base = temporary.newFile("base.apk").apply { writeBytes(ByteArray(valid.size)) }
    val stamp = base.lastModified()
    val info = packageInfo(base)
    val repository = object : InstalledAppRepository by GlobalContext.get().get<InstalledAppRepository>() {
      override fun getApplicationMap(forceUpdate: Boolean) = mapOf(info.packageName to info)
    }
    val chart = AndroidPageSizeChartSource(repository)
    val item = LCItem(info.packageName, "test", "1", 1, 0, 0, false, ARMV8.toShort(), 0, 35, 0)
    val items = listOf(item)
    assertEquals(listOf(item), chart.alignmentGroups(items, showSystemApps = true) {}.notSupport16KB)
    base.writeBytes(valid)
    assertTrue(base.setLastModified(stamp))
    assertEquals(listOf(item), chart.alignmentGroups(items, showSystemApps = true) {}.support16KB)
    base.writeBytes(apk("legacy.apk", library to elf(true, 4096)).readBytes())
    assertTrue(base.setLastModified(stamp + 2000))
    assertEquals(listOf(item), chart.alignmentGroups(items, showSystemApps = true) {}.notSupport16KB)
  }

  private fun packageInfo(base: File, vararg splits: File) = PackageInfo().apply {
    packageName = "example.native"
    applicationInfo = ApplicationInfo().also {
      it.packageName = packageName
      it.sourceDir = base.path
      it.splitSourceDirs = splits.map(File::getPath).toTypedArray()
    }
  }

  private fun apk(name: String, vararg entries: Pair<String, ByteArray>): File = temporary.newFile(name).also { file ->
    ZipOutputStream(file.outputStream()).use { zip ->
      for ((path, bytes) in entries) {
        zip.putNextEntry(ZipEntry(path))
        zip.write(bytes)
      }
    }
  }

  // Minimal ELF headers with one PT_LOAD per alignment. No executable code is needed.
  private fun elf(is64Bit: Boolean, vararg alignments: Int): ByteArray {
    val header = if (is64Bit) 64 else 52
    val stride = if (is64Bit) 56 else 32
    val bytes = ByteBuffer.allocate(header + stride * alignments.size).order(ByteOrder.LITTLE_ENDIAN)
    bytes.putInt(0, 0x464c457f)
    bytes.put(4, if (is64Bit) 2 else 1)
    bytes.put(5, 1)
    bytes.put(6, 1)
    bytes.putShort(16, 3)
    bytes.putShort(18, if (is64Bit) 183 else 40)
    bytes.putInt(20, 1)
    if (is64Bit) bytes.putLong(32, header.toLong()) else bytes.putInt(28, header)
    val sizes = if (is64Bit) 52 else 40
    bytes.putShort(sizes, header.toShort())
    bytes.putShort(sizes + 2, stride.toShort())
    bytes.putShort(sizes + 4, alignments.size.toShort())
    alignments.forEachIndexed { index, alignment ->
      val offset = header + stride * index
      bytes.putInt(offset, 1)
      if (is64Bit) bytes.putLong(offset + 48, alignment.toLong()) else bytes.putInt(offset + 28, alignment)
    }
    return bytes.array()
  }
}
