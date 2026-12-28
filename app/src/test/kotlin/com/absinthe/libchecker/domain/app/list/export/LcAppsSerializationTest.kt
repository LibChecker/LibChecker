package com.absinthe.libchecker.domain.app.list.export

import com.absinthe.libchecker.utils.JsonUtil
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class LcAppsSerializationTest {
  @Test
  fun preservesLegacyJsonIncludingNullsAndNestedFields() {
    val json = JsonUtil.json
    for (fixture in listOf("full", "nullable")) {
      val input = javaClass.getResource("/lcapps/$fixture.json")!!.readText()
      val report = json.decodeFromString<ExportReport>(input)
      val output = ByteArrayOutputStream()
      LcAppsArchiveWriter(output).use { archive ->
        runBlocking { archive.writeReports { write -> repeat(2) { write(report) } } }
      }
      val actual = ZipInputStream(output.toByteArray().inputStream()).use {
        assertEquals("apps.json", it.nextEntry.name)
        it.readBytes().decodeToString()
      }
      assertEquals(List(2) { json.parseToJsonElement(input) }, json.parseToJsonElement(actual).jsonArray.toList())
      assertFalse(actual.contains("\"all\":"))
      assertTrue(actual.contains("9007199254740993"))
      // Compare the wire tokens too: generic JSON parsing rounds large integers.
      val largeInteger = Regex("9007199254740993")
      assertEquals(2 * largeInteger.findAll(input).count(), largeInteger.findAll(actual).count())
    }
  }

  @Test
  fun keepsProductionEntryOrderAndReportOrderAcrossBatches() {
    val input = javaClass.getResource("/lcapps/nullable.json")!!.readText()
    val report = JsonUtil.json.decodeFromString<ExportReport>(input)
    val png = Base64.decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=")
    val bytes = ByteArrayOutputStream()
    LcAppsArchiveWriter(bytes).use { archive ->
      val entry = archive.writeIcon("example.17", 0, png)
      runBlocking {
        archive.writeReports { writer ->
          repeat(17) { index ->
            val icon = if (index == 0) entry else null
            val info = report.apkInfo.copy(packageName = "example.${17 - index}", icon = icon)
            writer(report.copy(apkInfo = info))
          }
        }
      }
    }
    ZipInputStream(ByteArrayInputStream(bytes.toByteArray())).use { zip ->
      assertEquals("icons/example.17.png", zip.nextEntry.name)
      kotlin.test.assertContentEquals(png, zip.readBytes())
      assertEquals("apps.json", zip.nextEntry.name)
      val reports = JsonUtil.json.parseToJsonElement(zip.readBytes().decodeToString()).jsonArray
      // Synthetic package data serialized by the hand-written writer at 2806dcf6.
      ZipInputStream(requireNotNull(javaClass.getResourceAsStream("/lcapps/legacy-2806dcf6.lcapps"))).use { legacy ->
        assertEquals("icons/example.17.png", legacy.nextEntry.name)
        kotlin.test.assertContentEquals(png, legacy.readBytes())
        assertEquals("apps.json", legacy.nextEntry.name)
        assertEquals(JsonUtil.json.parseToJsonElement(legacy.readBytes().decodeToString()), reports)
      }
      val apps = reports.map { it.jsonObject.getValue("apkInfo").jsonObject }
      assertEquals((17 downTo 1).map { "example.$it" }, apps.map { it.getValue("packageName").jsonPrimitive.content })
      assertEquals("icons/example.17.png", apps.first().getValue("icon").jsonObject.getValue("path").jsonPrimitive.content)
      assertTrue(apps.drop(1).none { "icon" in it })
      assertEquals(null, zip.nextEntry)
    }
  }

  @Test
  fun iconConstructionKeepsLegacyConstants() {
    val json = JsonUtil.json.encodeToString(IconEntry("icons/app.png", 123))
    assertTrue(json.contains("\"mimeType\":\"image/png\""))
    assertTrue(json.contains("\"dataUri\":\"\""))
    assertFalse(json.contains("resourceId"))
  }
}
