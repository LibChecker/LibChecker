package com.absinthe.libchecker.utils.apk

import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ApkSelectionTest {
  private val base = mapOf("package" to "app", "versionCode" to "0x10")

  @Test fun manifestSplitNameIsStableAcrossArchiveEntryRenames() {
    fun names(path: String) = selectApkMembers("app", listOf("base", path), false, {}) {
      if (it == "base") base else base + ("split" to "feature")
    }.splitNames
    assertContentEquals(arrayOf("feature"), names("split_feature.apk"))
    assertContentEquals(names("split_feature.apk"), names("split_feature_v2.apk"))
  }

  @Test fun selectionResolvesDuplicatesByPathAndPreservesOriginalResourceOrder() {
    val files = listOf("base", "z", "b", "foreign", "a", "stale", "broken")
    val reads = mutableListOf<String>()
    val result = selectApkMembers("app", files, false, {}) { file ->
      reads += file
      when (file) {
        "base" -> base
        "foreign" -> base + mapOf("package" to "other", "split" to "feature")
        "stale" -> base + mapOf("versionCodeMajor" to "1", "split" to "another")
        "broken" -> error("unreadable")
        "z" -> base + ("split" to "config")
        else -> base + mapOf("versionCode" to "020", "split" to "feature")
      }
    }
    assertEquals(listOf("base") + files.drop(1).sorted(), reads)
    assertEquals(listOf("base", "z", "a"), result.files)
    assertContentEquals(arrayOf("config", "feature"), result.splitNames)
    assertFalse(result.identitiesRead)
    val trusted = selectApkMembers("app", files, true, {}) { error("Unexpected metadata read") }
    assertEquals(files, trusted.files)
    assertTrue(trusted.identitiesRead)
  }

  @Test fun matchesLegacyLongDecodeForSignedOctalDecimalHexAndMalformedValues() {
    for (text in listOf("0", "08", "-010", "0x10", "+#FF", "-0X8000000000000000", "0xFFFFFFFF", "-1", "4294967296", "1_0", "0x+1", "++1", "0x", "", " 5", "9223372036854775808")) {
      val expected = runCatching { java.lang.Long.decode(text) }.getOrNull()
      val fields = mapOf("versionCode" to text, "versionCodeMajor" to "3")
      if (expected == null) {
        assertFailsWith<NumberFormatException>(text) { fields.apkVersionCode() }
      } else {
        assertEquals((3L shl 32) or (expected and 0xffffffffL), fields.apkVersionCode(), text)
      }
    }
  }

  @Test fun cancellationCannotBecomeAnIncompleteSelection() {
    assertFailsWith<CancellationException> {
      selectApkMembers("app", listOf("base", "a"), false, {}) { if (it == "base") base else throw CancellationException() }
    }
  }
}
