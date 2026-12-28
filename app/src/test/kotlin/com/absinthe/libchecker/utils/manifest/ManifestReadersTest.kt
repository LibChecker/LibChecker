package com.absinthe.libchecker.utils.manifest

import com.absinthe.libchecker.domain.app.detail.model.StaticLibItem
import com.absinthe.libchecker.utils.IntentFilterUtils
import com.absinthe.libchecker.utils.ParsedIntentFilter
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.lang.reflect.InvocationTargetException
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
import pxb.android.Res_value
import pxb.android.axml.AxmlWriter
import pxb.android.axml.NodeVisitor

class ManifestReadersTest {
  @get:Rule
  val temporaryFolder = TemporaryFolder()

  @Test
  fun apkIdentityUsesOnlyRootAttributesInTheirExpectedNamespace() {
    val android = "http://schemas.android.com/apk/res/android"
    val writer = AxmlWriter()
    writer.ns("android", android, 1)
    val root = writer.child(null, "manifest")
    root.attribute("package", "sample.app")
    root.attribute("split", "config.resources")
    root.attr(android, "versionCode", 0x0101021b, null, Res_value(Res_value.TYPE_INT_DEC, 7, null, null))
    root.attribute("versionCode", 99)
    root.child(null, "application").apply {
      attribute("package", "other.app")
      attribute("split", "other.split")
      attr(android, "versionCode", 0x0101021b, null, Res_value(Res_value.TYPE_INT_DEC, 99, null, null))
      end()
    }
    root.end()
    writer.end()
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
    val writer = AxmlWriter()
    val manifest = writer.child(null, "manifest")
    manifest.child(null, "uses-permission").apply {
      attribute("name", "sample.permission")
      attribute("maxSdkVersion", 30)
      end()
    }
    manifest.end()
    writer.end()
    val bytes = writer.toByteArray()
    assertEquals(mapOf("sample.permission" to 30), HiddenPermissionsReader.getHiddenPermissions(archive(bytes)))
    val apk = archive(bytes.copyOf(16 * 1024 * 1024 + 1))
    assertTrue(HiddenPermissionsReader.getHiddenPermissions(apk).isEmpty())
  }

  @Test
  fun oversizedIntentFilterManifestFailsBeforeAxmlParsing() {
    val apk = archive(ByteArray(ManifestReader.MAX_MANIFEST_BYTES + 1))
    val parse = IntentFilterUtils::class.java.getDeclaredMethod("parseComponentsFromManifest", String::class.java)
    parse.isAccessible = true

    val failure = assertFailsWith<InvocationTargetException> {
      parse.invoke(IntentFilterUtils, apk.absolutePath)
    }
    assertTrue(failure.cause is IllegalArgumentException)
  }

  @Test
  fun readsAllFiveViewsOfTheSameManifest() {
    val writer = AxmlWriter()
    val manifest = writer.child(null, "manifest")
    manifest.attribute("package", "sample.app")
    manifest.child(null, "uses-sdk").apply {
      attribute("minSdkVersion", 24)
      end()
    }
    manifest.child(null, "uses-permission").apply {
      attribute("name", "sample.permission")
      attribute("maxSdkVersion", 30)
      end()
    }
    manifest.child(null, "application").apply {
      attribute("label", "Sample")
      child(null, "service").apply {
        attribute("name", ".Service")
        end()
      }
      child(null, "uses-static-library").apply {
        attribute("name", "sample.library")
        attribute("version", 3)
        attribute("certDigest", "digest")
        end()
      }
      end()
    }
    manifest.end()
    writer.end()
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
    val writer = AxmlWriter()
    writer.ns("android", ANDROID_NS, 1)
    val manifest = writer.child(null, "manifest")
    manifest.attribute("package", "sample.app")
    val app = manifest.child(null, "application")
    fun NodeVisitor.android(name: String, text: String) = attr(ANDROID_NS, name, -1, null, Res_value.newStringValue(text))
    fun NodeVisitor.reference(name: String, id: Int) = attr(ANDROID_NS, name, -1, null, Res_value(Res_value.TYPE_REFERENCE, id, null, null))
    app.child(null, "activity-alias").apply {
      android("name", ".Alias")
      android("targetActivity", ".Main")
      reference("icon", 101)
      child(null, "intent-filter").apply {
        reference("icon", 102)
        child(null, "action").apply {
          android("name", "first")
          end()
        }
        child(null, "action").apply {
          android("name", "second")
          end()
        }
        child(null, "category").apply {
          android("name", "category")
          end()
        }
        child(null, "data").apply {
          android("scheme", "https")
          end()
        }
        end()
      }
      child(null, "intent-filter").end()
      child(null, "meta-data").apply {
        android("name", "component")
        android("value", "ignored")
        reference("resource", 103)
        end()
      }
      end()
    }
    app.child(null, "meta-data").apply {
      android("name", "missing")
      end()
    }
    app.child(null, "meta-data").apply {
      android("value", "orphan")
      end()
    }
    app.child(null, "meta-data").apply {
      android("name", "app")
      reference("value", 104)
      end()
    }
    for (tag in listOf("service", "receiver", "activity")) {
      app.child(null, tag).apply {
        android("name", ".$tag")
        child(null, "intent-filter").end()
        end()
      }
    }
    app.end()
    manifest.end()
    writer.end()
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
    assertEquals(expected, ApplicationReader.getCheckedManifestProperties(archive(bytes)))
    assertEquals(expected, ManifestReader.getManifestProperties(bytes, arrayOf("label")))
  }

  @Test
  fun invalidComponentNameSkipsOnlyThatComponent() {
    val bytes = brokenStringManifest { app ->
      app.child(null, "activity").apply {
        attribute("name", ".Invalid")
        end()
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
        attr(ANDROID_NS, "name", android.R.attr.name, null, Res_value.newStringValue("key"))
        attr(ANDROID_NS, "value", android.R.attr.value, null, Res_value.newStringValue("invalid"))
        end()
      }
    }
    assertEquals(mapOf("key" to null), FullManifestReader(bytes).previewMetadata)
  }

  private fun brokenStringManifest(attributeIndex: Int = 0, declare: (NodeVisitor) -> Unit): ByteArray {
    val writer = AxmlWriter()
    writer.ns("android", ANDROID_NS, 1)
    val root = writer.child(null, "manifest")
    val app = root.child(null, "application")
    declare(app)
    app.child(null, "service").apply {
      attribute("name", ".Service")
      end()
    }
    app.end()
    root.end()
    writer.end()
    // Keep the XML structure valid but replace the selected typed string index with NO_ENTRY.
    val bytes = writer.toByteArray()
    val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    var chunk = 8
    while (chunk < bytes.size) {
      if (data.getShort(chunk).toInt() == 0x102 && data.getShort(chunk + 28) > attributeIndex) {
        val attr = chunk + 16 + data.getShort(chunk + 24) + attributeIndex * data.getShort(chunk + 26)
        check(data.get(attr + 15).toInt() == Res_value.TYPE_STRING)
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
      val writer = AxmlWriter()
      val root = writer.child(null, "manifest")
      val node = if (tag == "manifest") root else root.child(null, tag)
      node.attribute("a", "first")
      node.attr(null, "b", -1, null, Res_value(Res_value.TYPE_REFERENCE, 0x7f010001, null, null))
      if (node !== root) node.end()
      root.end()
      writer.end()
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
    val writer = AxmlWriter()
    val root = writer.child(null, "manifest")
    root.attribute("a", "root")
    root.child(null, "application").apply {
      attribute("a", "application")
      attribute("ignored", "ignored")
      end()
    }
    root.end()
    writer.end()
    assertEquals(mapOf("a" to "root"), ManifestReader.getManifestProperties(writer.toByteArray(), arrayOf("a")))
  }

  @Test
  fun preservesNullTypedAttributeHandling() {
    val nullValue = Res_value(Res_value.TYPE_NULL, 0, null, null)
    for (tag in listOf("manifest", "application", "uses-sdk", "overlay")) {
      for (nullLast in listOf(false, true)) {
        val writer = AxmlWriter()
        val root = writer.child(null, "manifest")
        val node = if (tag == "manifest") root else root.child(null, tag)
        node.attr(null, "a", -1, null, if (nullLast) Res_value(Res_value.TYPE_STRING, 0, "first", null) else nullValue)
        node.attr(null, "b", -1, null, if (nullLast) nullValue else Res_value(Res_value.TYPE_STRING, 0, "last", null))
        if (node !== root) node.end()
        root.end()
        writer.end()
        val expected = buildMap<String, Any> {
          if (tag == "overlay") put("overlay", true)
          if (nullLast && (tag == "manifest" || tag == "application")) put("a", "first")
          val lastValue = if (nullLast) nullValue.toString() else "last"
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

  private fun NodeVisitor.attribute(name: String, value: Any) {
    val typedValue = if (value is Int) {
      Res_value(Res_value.TYPE_INT_DEC, value, null, null)
    } else {
      Res_value(Res_value.TYPE_STRING, 0, value.toString(), null)
    }
    attr(null, name, -1, null, typedValue)
  }
}
