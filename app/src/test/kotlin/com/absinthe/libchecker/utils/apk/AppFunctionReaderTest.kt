package com.absinthe.libchecker.utils.apk

import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.fixtures.XmlFixture
import com.absinthe.libchecker.fixtures.XmlTag
import com.absinthe.libchecker.fixtures.XmlValue
import java.io.EOFException
import java.util.zip.ZipEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AppFunctionReaderTest {
  @Test
  fun decompressionBudgetIsSharedAcrossFiles() {
    val budget = AppFunctionReader.ReadBudget()
    val chunk = ByteArray(1024 * 1024)
    repeat(8) { assertEquals(chunk.size, budget.read(chunk.inputStream()).size) }
    assertFailsWith<IllegalArgumentException> { budget.read(byteArrayOf(1).inputStream()) }
  }

  @Test
  fun declaredSizeMustMatchStreamAndShareTheDecompressionBudget() {
    val budget = AppFunctionReader.ReadBudget()
    val chunk = ByteArray(1024 * 1024)
    repeat(8) { assertEquals(chunk.size, budget.read(chunk.inputStream(), size = chunk.size.toLong()).size) }
    assertFailsWith<IllegalArgumentException> { budget.read(byteArrayOf(1).inputStream()) }
    val fresh = AppFunctionReader.ReadBudget()
    assertFailsWith<IllegalArgumentException> { fresh.read(chunk.inputStream(), size = Long.MAX_VALUE) }
    assertFailsWith<IllegalArgumentException> { fresh.read(chunk.inputStream(), 1, 2) }
    assertFailsWith<IllegalArgumentException> { fresh.read(chunk.inputStream(), size = 1) }
    assertFailsWith<EOFException> { fresh.read(byteArrayOf(1).inputStream(), size = 2) }
  }

  @Test
  fun rejectsEntryAtTheFirstBytePastItsLimit() {
    val budget = AppFunctionReader.ReadBudget()
    assertEquals(4, budget.read(ByteArray(4).inputStream(), 4).size)
    assertFailsWith<IllegalArgumentException> { budget.read(ByteArray(5).inputStream(), 4) }
  }

  @Test
  fun readsApplicationAndServiceAssetsWithTheAndroidNamespace() {
    val writer = XmlFixture()
    writer.namespace("android", ANDROID)
    val root = writer.child(null, "manifest")
    val app = root.child(null, "application")
    app.property("android.app.appfunctions.v2", "runtime.xml, second.xml")
    val service = app.child(null, "service")
    service.property("android.app.appfunctions.v2", "custom.xml")
    service.property("android.app.appfunctions", "legacy.xml")
    service.child(null, "property").apply {
      attr(ANDROID, "value", android.R.attr.value, null, XmlValue.text("orphan.xml"))
    }
    service.child(null, "property").apply {
      attr(ANDROID, "name", android.R.attr.name, null, XmlValue.text("android.app.appfunctions"))
    }
    service.property("other", "unrelated.xml")
    service.property("android.app.appfunctions.v2", "../outside.xml")
    service.property("android.app.appfunctions.v2", "spoof.xml", "urn:other")
    assertEquals(listOf("runtime.xml", "second.xml", "custom.xml", "legacy.xml"), AppFunctionReader.readAssetNames(writer.toByteArray()))
  }

  @Test
  fun globalAssetBudgetStopsAtFirstExcessAndCountsDuplicatesOnce() {
    var opened = 0
    fun member(range: IntRange) = object : IZipFile {
      override fun getZipEntries() = error("No enumeration expected")
      override fun getEntry(name: String): ZipEntry {
        assertEquals("AndroidManifest.xml", name)
        opened++
        return ZipEntry(name)
      }
      override fun getInputStream(entry: ZipEntry) = XmlFixture().apply {
        namespace("android", ANDROID)
        val root = child(null, "manifest")
        val app = root.child(null, "application")
        app.property("android.app.appfunctions", range.joinToString(",") { "$it.xml" })
      }.toByteArray().inputStream()
      override fun close() = error("Borrowed archive closed")
    }
    val scan = AppFunctionReader.Scan({})
    scan.collect("base", member(1..40))
    scan.collect("duplicate", member(1..40))
    scan.collect("limit", member(41..64))
    scan.collect("excess", member(65..65))
    scan.collect("ignored", member(66..66))
    assertEquals(4, opened)
    assertEquals(emptyList<Any>(), scan.finish(listOf("base", "duplicate", "limit", "excess", "ignored")))
  }

  @Test
  fun borrowedMembersKeepDeclaredAssetOrderEvenWhenScannedOutOfOrder() {
    val lookups = mutableListOf<String>()
    fun member(asset: String?) = object : IZipFile {
      override fun getZipEntries() = error("No enumeration expected")
      override fun getEntry(name: String): ZipEntry? {
        if (name == "AndroidManifest.xml") return ZipEntry(name)
        lookups.add(name)
        return null
      }
      override fun getInputStream(entry: ZipEntry) = XmlFixture().apply {
        namespace("android", ANDROID)
        val root = child(null, "manifest")
        val app = root.child(null, "application")
        if (asset != null) app.property("android.app.appfunctions", asset)
      }.toByteArray().inputStream()
      override fun close() = error("Borrowed archive closed")
    }
    val scan = AppFunctionReader.Scan({})
    val base = member(null)
    scan.collect("base", base)
    scan.collect("a", member("a.xml"))
    scan.collect("z", member("z.xml"))
    scan.finish(listOf("base", "z", "a"), base)
    assertEquals(listOf("assets/z.xml", "assets/a.xml"), lookups)
  }

  private fun XmlTag.property(name: String, asset: String, namespace: String = ANDROID) {
    child(null, "property").apply {
      attr(namespace, "name", 0x01010003, null, XmlValue.text(name))
      attr(namespace, "value", 0x01010024, null, XmlValue.text(asset))
    }
  }

  private companion object {
    const val ANDROID = "http://schemas.android.com/apk/res/android"
  }
}
