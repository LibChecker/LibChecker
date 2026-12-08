package com.absinthe.libchecker.domain.app.list.export

import com.absinthe.libchecker.utils.JsonUtil
import com.squareup.moshi.JsonWriter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LcAppsSerializationTest {
  @Test
  fun preservesLegacyJsonIncludingNullsAndNestedFields() {
    val adapter = JsonUtil.moshi.adapter(ExportReport::class.java)
    val json = JsonUtil.moshi.adapter(Any::class.java)
    for (fixture in listOf("full", "nullable")) {
      val input = javaClass.getResource("/lcapps/$fixture.json")!!.readText()
      val report = requireNotNull(adapter.fromJson(input))
      val expected = input
      val output = Buffer()
      val writer = JsonWriter.of(output)
      writer.beginArray()
      repeat(2) { writeReport(writer, report) }
      writer.endArray()
      writer.flush()
      val actual = output.readUtf8()
      assertEquals(listOf(json.fromJson(expected), json.fromJson(expected)), json.fromJson(actual))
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
    val report = requireNotNull(JsonUtil.moshi.adapter(ExportReport::class.java).fromJson(input))
    val png = java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=")
    val bytes = ByteArrayOutputStream()
    LcAppsArchiveWriter(bytes).use { archive ->
      val entry = archive.writeIcon("example.17", 0, png)
      kotlinx.coroutines.runBlocking {
        archive.writeReports { writer ->
          repeat(17) { index ->
            val icon = if (index == 0) entry else null
            val info = report.apkInfo.copy(packageName = "example.${17 - index}", icon = icon)
            writeReport(writer, report.copy(apkInfo = info))
          }
        }
      }
    }
    ZipInputStream(ByteArrayInputStream(bytes.toByteArray())).use { zip ->
      assertEquals("icons/example.17.png", zip.nextEntry.name)
      org.junit.Assert.assertArrayEquals(png, zip.readBytes())
      assertEquals("apps.json", zip.nextEntry.name)
      val reports = JsonUtil.moshi.adapter(Any::class.java).fromJson(zip.readBytes().decodeToString()) as List<*>
      // Synthetic package data serialized by the hand-written writer at 2806dcf6.
      ZipInputStream(requireNotNull(javaClass.getResourceAsStream("/lcapps/legacy-2806dcf6.lcapps"))).use { legacy ->
        assertEquals("icons/example.17.png", legacy.nextEntry.name)
        org.junit.Assert.assertArrayEquals(png, legacy.readBytes())
        assertEquals("apps.json", legacy.nextEntry.name)
        assertEquals(JsonUtil.moshi.adapter(Any::class.java).fromJson(legacy.readBytes().decodeToString()), reports)
      }
      val apps = reports.map { (it as Map<*, *>)["apkInfo"] as Map<*, *> }
      assertEquals((17 downTo 1).map { "example.$it" }, apps.map { it["packageName"] })
      assertEquals("icons/example.17.png", (apps.first()["icon"] as Map<*, *>)["path"])
      assertTrue(apps.drop(1).none { "icon" in it })
      assertEquals(null, zip.nextEntry)
    }
  }

  @Test
  fun iconConstructionKeepsLegacyConstants() {
    val adapter = JsonUtil.moshi.adapter(IconEntry::class.java)
    val json = adapter.toJson(IconEntry("icons/app.png", 123))
    assertTrue(json.contains("\"mimeType\":\"image/png\""))
    assertTrue(json.contains("\"dataUri\":\"\""))
    assertFalse(json.contains("resourceId"))
  }
}
