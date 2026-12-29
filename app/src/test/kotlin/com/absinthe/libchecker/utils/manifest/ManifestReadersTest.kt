package com.absinthe.libchecker.utils.manifest

import android.util.TypedValue
import com.absinthe.libchecker.domain.app.detail.model.StaticLibItem
import com.absinthe.libchecker.fixtures.XmlFixture
import com.absinthe.libchecker.fixtures.XmlTag
import com.absinthe.libchecker.fixtures.XmlValue
import com.absinthe.libchecker.utils.IntentFilterUtils
import com.absinthe.libchecker.utils.ParsedIntentFilter
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class ManifestReadersTest {
  @get:Rule
  val temporaryFolder = TemporaryFolder()

  @Test
  fun apkIdentityUsesOnlyRootAttributesInTheirExpectedNamespace() {
    val android = "http://schemas.android.com/apk/res/android"
    val writer = XmlFixture()
    writer.namespace("android", android)
    val root = writer.child(null, "manifest")
    root.attribute("package", "sample.app")
    root.attribute("split", "config.resources")
    root.attr(android, "versionCode", 0x0101021b, null, XmlValue(TypedValue.TYPE_INT_DEC, 7))
    root.attribute("versionCode", 99)
    root.child(null, "application").apply {
      attribute("package", "other.app")
      attribute("split", "other.split")
      attr(android, "versionCode", 0x0101021b, null, XmlValue(TypedValue.TYPE_INT_DEC, 99))
    }
    assertEquals(
      mapOf("package" to "sample.app", "split" to "config.resources", "versionCode" to "7"),
      ManifestReader.getApkIdentity(writer.toByteArray())
    )
    assertFailsWith<Exception> {
      ManifestReader.getApkIdentity(byteArrayOf(1, 2, 3))
    }
  }

  @Test
  fun stopsReadingAnUnboundedManifest() {
    var bytesRead = 0
    val input = object : InputStream() {
      override fun read(): Int {
        bytesRead++
        return 0
      }
      override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        bytesRead += length
        check(bytesRead <= ManifestReader.MAX_MANIFEST_BYTES + 1)
        return length
      }
    }
    assertNull(ManifestReader.getBytesFromInputStream(input))
    assertEquals(ManifestReader.MAX_MANIFEST_BYTES + 1, bytesRead)
  }

  @Test
  fun preservesContentAndCallerStreamOwnershipAtTheLimit() {
    for (size in listOf(0, 19, ManifestReader.MAX_MANIFEST_BYTES)) {
      val bytes = ByteArray(size) { it.toByte() }
      var closed = false
      val input = object : ByteArrayInputStream(bytes) {
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = super.read(buffer, offset, minOf(length, 997))

        override fun close() {
          closed = true
        }
      }
      assertContentEquals(bytes, ManifestReader.getBytesFromInputStream(input))
      assertFalse(closed)
    }
  }

  @Test
  fun readsKnownSizeDirectlyAndRejectsAnIncorrectZipSize() {
    val bytes = ByteArray(32 * 1024) { it.toByte() }
    var readBuffer: ByteArray? = null
    val input = object : ByteArrayInputStream(bytes) {
      override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        readBuffer = buffer
        return super.read(buffer, offset, minOf(length, 997))
      }
    }
    val result = ManifestReader.getBytesFromInputStream(input, bytes.size.toLong())
    assertContentEquals(bytes, result)
    assertSame(readBuffer, result)
    for (declaredSize in listOf(bytes.size - 1, bytes.size + 1, ManifestReader.MAX_MANIFEST_BYTES + 1)) {
      assertNull(ManifestReader.getBytesFromInputStream(bytes.inputStream(), declaredSize.toLong()))
    }
  }

  @Test
  fun oversizedHiddenPermissionsManifestReturnsNoPermissions() {
    val writer = XmlFixture()
    val manifest = writer.child(null, "manifest")
    manifest.child(null, "uses-permission").apply {
      attribute("name", "sample.permission")
      attribute("maxSdkVersion", 30)
    }
    val bytes = writer.toByteArray()
    assertEquals(mapOf("sample.permission" to 30), HiddenPermissionsReader.getHiddenPermissions(archive(bytes)))
    val apk = archive(bytes.copyOf(16 * 1024 * 1024 + 1))
    assertTrue(HiddenPermissionsReader.getHiddenPermissions(apk).isEmpty())
  }

  @Test
  fun oversizedIntentFilterManifestFailsBeforeAxmlParsing() {
    val apk = archive(ByteArray(ManifestReader.MAX_MANIFEST_BYTES + 1))
    assertFailsWith<IllegalArgumentException> {
      IntentFilterUtils.parseComponentsFromManifest(apk.absolutePath)
    }
  }

  @Test
  fun readsAllFiveViewsOfTheSameManifest() {
    val writer = XmlFixture()
    val manifest = writer.child(null, "manifest")
    manifest.attribute("package", "sample.app")
    manifest.child(null, "uses-sdk").apply {
      attribute("minSdkVersion", 24)
    }
    manifest.child(null, "uses-permission").apply {
      attribute("name", "sample.permission")
      attribute("maxSdkVersion", 30)
    }
    manifest.child(null, "application").apply {
      attribute("label", "Sample")
      child(null, "service").apply {
        attribute("name", ".Service")
      }
      child(null, "uses-static-library").apply {
        attribute("name", "sample.library")
        attribute("version", 3)
        attribute("certDigest", "digest")
      }
    }
    val bytes = writer.toByteArray()
    val apk = archive(bytes)
    val demands = arrayOf("package", "minSdkVersion")
    assertEquals(mapOf("package" to "sample.app", "minSdkVersion" to "24"), ManifestReader.getManifestProperties(bytes, demands))
    assertEquals(ManifestReader.getManifestProperties(bytes, demands), ManifestReader.getManifestProperties(apk, demands))
    assertEquals(mapOf("label" to "Sample"), ApplicationReader.getManifestProperties(bytes))
    assertEquals(ApplicationReader.getManifestProperties(bytes), ApplicationReader.getManifestProperties(apk))
    val full = FullManifestReader(bytes)
    assertEquals("sample.app", full.properties["package"])
    val fullFile = FullManifestReader(apk)
    assertEquals(full.properties, fullFile.properties)
    assertEquals(full.permissionList, fullFile.permissionList)
    assertEquals(full.services, fullFile.services)
    assertEquals(listOf("sample.permission"), full.permissionList)
    assertEquals(listOf(".Service"), full.services)
    assertEquals(mapOf("sample.permission" to 30), HiddenPermissionsReader.getHiddenPermissions(apk))
    assertEquals(mapOf("sample.library" to StaticLibItem("sample.library", 3, "digest")), StaticLibraryReader.getStaticLibrary(apk))
  }

  @Test
  fun siblingComponentsKeepTheirOwnFiltersIconsAndMetadata() {
    val writer = XmlFixture()
    writer.namespace("android", ANDROID_NS)
    val manifest = writer.child(null, "manifest")
    manifest.attribute("package", "sample.app")
    val app = manifest.child(null, "application")
    fun XmlTag.android(name: String, text: String) = attr(ANDROID_NS, name, -1, null, XmlValue.text(text))
    fun XmlTag.reference(name: String, id: Int) = attr(ANDROID_NS, name, -1, null, XmlValue(TypedValue.TYPE_REFERENCE, id))
    app.child(null, "activity-alias").apply {
      android("name", ".Alias")
      android("targetActivity", ".Main")
      reference("icon", 101)
      child(null, "intent-filter").apply {
        reference("icon", 102)
        child(null, "action").apply {
          android("name", "first")
        }
        child(null, "action").apply {
          android("name", "second")
        }
        child(null, "category").apply {
          android("name", "category")
        }
        child(null, "data").apply {
          android("scheme", "https")
        }
      }
      child(null, "intent-filter")
      child(null, "meta-data").apply {
        android("name", "component")
        android("value", "ignored")
        reference("resource", 103)
      }
    }
    app.child(null, "meta-data").apply {
      android("name", "missing")
    }
    app.child(null, "meta-data").apply {
      android("value", "orphan")
    }
    app.child(null, "meta-data").apply {
      android("name", "app")
      reference("value", 104)
    }
    for (tag in listOf("service", "receiver", "activity")) {
      app.child(null, tag).apply {
        android("name", ".$tag")
        child(null, "intent-filter")
      }
    }
    val bytes = writer.toByteArray()
    val full = FullManifestReader(bytes)
    assertEquals(mapOf("app" to 104), full.previewMetadata)
    val entry = full.declaredActivities.first().metadata!!.getValue("component")
    assertTrue(entry.resourceId)
    assertEquals(103, entry.value.data)
    assertTrue(full.declaredActivities.first().hasIntentFilter)
    assertTrue(full.declaredServices.single().hasIntentFilter)
    assertFalse(full.declaredReceivers.single().hasIntentFilter)
    assertFalse(full.declaredActivities.last().hasIntentFilter)
    val components = IntentFilterUtils.parseComponentsFromManifest(bytes)
    assertEquals(listOf("Alias", "service", "receiver", "activity").map { "sample.app.$it" }, components.map { it.className })
    val empty = ParsedIntentFilter(emptyList(), emptyList(), emptyList())
    val first = ParsedIntentFilter(listOf("first", "second"), listOf("category"), listOf("https"), 102)
    assertEquals(listOf(first, empty), components.first().intentFilters)
    assertEquals("sample.app.Main", components.first().targetActivity)
    assertEquals(101, components.first().icon)
    for (component in components.drop(1)) {
      assertEquals(listOf(empty), component.intentFilters)
      assertNull(component.targetActivity)
      assertEquals(0, component.icon)
    }
  }

  @Test
  fun invalidAttributeStringKeepsItsKeyAndLaterComponents() {
    val bytes = brokenStringManifest { app -> app.attribute("label", "invalid") }
    val full = FullManifestReader(bytes)
    assertEquals(listOf(".Service"), full.services)
    val expected = mapOf<String, Any?>("label" to null)
    assertEquals(expected, full.properties)
    assertEquals(expected, ApplicationReader.getManifestProperties(bytes))
    var incomplete = false
    assertEquals(expected, ApplicationReader.getCheckedManifestProperties(archive(bytes), onIncomplete = { incomplete = true }))
    assertTrue(incomplete)
    assertEquals(expected, ManifestReader.getManifestProperties(bytes, arrayOf("label")))
  }

  @Test
  fun invalidComponentNameSkipsOnlyThatComponent() {
    val bytes = brokenStringManifest { app ->
      app.child(null, "activity").apply {
        attribute("name", ".Invalid")
      }
    }
    val full = FullManifestReader(bytes)
    assertTrue(full.activities.isEmpty())
    assertEquals(listOf(".Service"), full.services)
    assertEquals(listOf(".Service"), FullManifestReader.readChecked(archive(bytes)).services)
  }

  @Test
  fun invalidMetadataStringRemainsNullInPreview() {
    val bytes = brokenStringManifest(attributeIndex = 1) { app ->
      app.child(null, "meta-data").apply {
        attr(ANDROID_NS, "name", android.R.attr.name, null, XmlValue.text("key"))
        attr(ANDROID_NS, "value", android.R.attr.value, null, XmlValue.text("invalid"))
      }
    }
    assertEquals(mapOf("key" to null), FullManifestReader(bytes).previewMetadata)
  }

  private fun brokenStringManifest(attributeIndex: Int = 0, declare: (XmlTag) -> Unit): ByteArray {
    val writer = XmlFixture()
    writer.namespace("android", ANDROID_NS)
    val root = writer.child(null, "manifest")
    val app = root.child(null, "application")
    declare(app)
    app.child(null, "service").apply {
      attribute("name", ".Service")
    }
    // Keep the XML structure valid but replace the selected typed string index with NO_ENTRY.
    val bytes = writer.toByteArray()
    val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    var chunk = 8
    while (chunk < bytes.size) {
      if (data.getShort(chunk).toInt() == 0x102 && data.getShort(chunk + 28) > attributeIndex) {
        val attr = chunk + 16 + data.getShort(chunk + 24) + attributeIndex * data.getShort(chunk + 26)
        check(data.get(attr + 15).toInt() == TypedValue.TYPE_STRING)
        data.putInt(attr + 16, -1)
        return bytes
      }
      chunk += data.getInt(chunk + 4)
    }
    error("Missing string attribute")
  }

  @Test
  fun missingAndMalformedManifestsKeepEmptyResults() {
    for (apk in listOf(archive(null), archive(byteArrayOf(1, 2, 3)))) {
      assertTrue(ManifestReader.getManifestProperties(apk, arrayOf("package")).isEmpty())
      assertTrue(ApplicationReader.getManifestProperties(apk).isEmpty())
      assertTrue(FullManifestReader(apk).properties.isEmpty())
      assertTrue(HiddenPermissionsReader.getHiddenPermissions(apk).isEmpty())
      assertTrue(StaticLibraryReader.getStaticLibrary(apk).isEmpty())
    }
    assertTrue(ManifestReader.getManifestProperties(byteArrayOf(1, 2, 3), arrayOf("package")).isEmpty())
    assertTrue(ApplicationReader.getManifestProperties(byteArrayOf(1, 2, 3)).isEmpty())
    assertTrue(FullManifestReader(byteArrayOf(1, 2, 3)).properties.isEmpty())
  }

  @Test
  fun preservesNodeWriteTimingAndTypedValues() {
    for (tag in listOf("manifest", "application", "uses-sdk", "overlay")) {
      val writer = XmlFixture()
      val root = writer.child(null, "manifest")
      val node = if (tag == "manifest") root else root.child(null, tag)
      node.attribute("a", "first")
      node.attr(null, "b", -1, null, XmlValue(TypedValue.TYPE_REFERENCE, 0x7f010001))
      val expected = buildMap<String, Any> {
        if (tag == "overlay") put("overlay", true)
        if (tag == "manifest" || tag == "application") put("a", "first")
        put("b", 0x7f010001)
      }
      val bytes = writer.toByteArray()
      val demands = arrayOf("a", "b")
      assertEquals(expected, ManifestReader.getManifestProperties(bytes, demands), message = tag)
      assertEquals(expected, ManifestReader.getManifestProperties(archive(bytes), demands), message = tag)
    }
  }

  @Test
  fun preservesRootEndOverwriteAndIgnoresUndemandedAttributes() {
    val writer = XmlFixture()
    val root = writer.child(null, "manifest")
    root.attribute("a", "root")
    root.child(null, "application").apply {
      attribute("a", "application")
      attribute("ignored", "ignored")
    }
    assertEquals(mapOf("a" to "root"), ManifestReader.getManifestProperties(writer.toByteArray(), arrayOf("a")))
  }

  @Test
  fun preservesNullTypedAttributeHandling() {
    val nullValue = XmlValue(TypedValue.TYPE_NULL, 0)
    for (tag in listOf("manifest", "application", "uses-sdk", "overlay")) {
      for (nullLast in listOf(false, true)) {
        val writer = XmlFixture()
        val root = writer.child(null, "manifest")
        val node = if (tag == "manifest") root else root.child(null, tag)
        node.attr(null, "a", -1, null, if (nullLast) XmlValue.text("first") else nullValue)
        node.attr(null, "b", -1, null, if (nullLast) nullValue else XmlValue.text("last"))
        val expected = buildMap<String, Any> {
          if (tag == "overlay") put("overlay", true)
          if (nullLast && (tag == "manifest" || tag == "application")) put("a", "first")
          val lastValue = if (nullLast) "[undefined]" else "last"
          put("b", lastValue)
        }
        assertEquals(expected, ManifestReader.getManifestProperties(writer.toByteArray(), arrayOf("a", "b")), message = "$tag nullLast=$nullLast")
      }
    }
  }

  private fun archive(manifest: ByteArray?) = temporaryFolder.newFile().apply {
    ZipOutputStream(outputStream()).use { zip ->
      zip.putNextEntry(ZipEntry(if (manifest == null) "other" else "AndroidManifest.xml"))
      zip.write(manifest ?: byteArrayOf())
      zip.closeEntry()
    }
  }

  private fun XmlTag.attribute(name: String, value: Any) {
    val typedValue = if (value is Int) {
      XmlValue(TypedValue.TYPE_INT_DEC, value)
    } else {
      XmlValue.text(value.toString())
    }
    attr(null, name, -1, null, typedValue)
  }
}
