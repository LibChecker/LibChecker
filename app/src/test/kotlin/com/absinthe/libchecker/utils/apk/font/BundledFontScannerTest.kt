package com.absinthe.libchecker.utils.apk.font

import com.absinthe.libchecker.compat.ZipFileCompat
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pxb.android.Res_value
import pxb.android.axml.AxmlWriter

class BundledFontScannerTest {
  @get:Rule val folder = TemporaryFolder()

  @Test
  fun readsFontHeadersAtAnyPathAndKeepsCollectionMembersDistinct() {
    val collection = ByteBuffer.allocate(12).putInt(0x74746366).putInt(0x10000).putInt(2).array()
    val base = apk(
      "standalone.apk",
      "res/RV.TTF" to trueType,
      "payload/type.OTC" to collection,
      "fake.ttf" to ByteArray(12),
      "truncated.otf" to trueType.copyOf(4),
      "web.woff" to trueType,
      "res/font/provider.xml" to trueType
    )
    ZipFileCompat(base).use { zip ->
      val scanner = BundledFontScanner("pkg", base.path, zip) {}
      assertEquals(
        listOf(
          BundledFontEntry(base.path, "res/RV.TTF", 0),
          BundledFontEntry(base.path, "payload/type.OTC", 0),
          BundledFontEntry(base.path, "payload/type.OTC", 1)
        ),
        scanner.entries
      )
    }
  }

  @Test
  fun aFontOnlyInAMatchingSplitUsesThatSplitsPath() {
    val base = apk("base.apk", "AndroidManifest.xml" to manifest("pkg", 8))
    ZipFileCompat(base).use { zip ->
      val scanner = BundledFontScanner("pkg", base.path, zip) {}
      val valid = apk("feature.apk", "AndroidManifest.xml" to manifest("pkg", 8, "feature"), "assets/shared.ttf" to trueType)
      val wrongVersion = apk("old.apk", "AndroidManifest.xml" to manifest("pkg", 7, "old"), "assets/shared.ttf" to trueType)
      val wrongPackage = apk("other.apk", "AndroidManifest.xml" to manifest("other", 8, "feature"), "assets/other.ttf" to trueType)
      val duplicateName = apk("duplicate.apk", "AndroidManifest.xml" to manifest("pkg", 8, "feature"), "assets/copy.ttf" to trueType)
      for (file in listOf(wrongVersion, wrongPackage, valid, duplicateName)) {
        ZipFileCompat(file).use { scanner.scanSplit(file.path, it) }
      }
      assertEquals(listOf(BundledFontEntry(valid.path, "assets/shared.ttf", 0)), scanner.entries)
    }
  }

  private val trueType = ByteBuffer.allocate(12).putInt(0x10000).putShort(1).array()

  private fun apk(filename: String, vararg entries: Pair<String, ByteArray>): File {
    val file = folder.newFile(filename)
    ZipOutputStream(file.outputStream()).use { zip ->
      for ((name, data) in entries) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(data)
        zip.closeEntry()
      }
    }
    return file
  }

  private fun manifest(packageName: String, version: Int, split: String? = null): ByteArray {
    val android = "http://schemas.android.com/apk/res/android"
    val writer = AxmlWriter()
    writer.ns("android", android, 1)
    val root = writer.child(null, "manifest")
    root.attr(null, "package", -1, packageName, Res_value.newStringValue(packageName))
    root.attr(android, "versionCode", 0x0101021b, null, Res_value(Res_value.TYPE_INT_DEC, version, null, null))
    if (split != null) root.attr(null, "split", -1, split, Res_value.newStringValue(split))
    root.end()
    writer.end()
    return writer.toByteArray()
  }
}
