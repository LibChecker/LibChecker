package com.absinthe.libchecker.utils.apk.locale

import android.util.TypedValue
import com.absinthe.libchecker.fixtures.XmlFixture
import com.absinthe.libchecker.fixtures.XmlValue
import io.github.libchecker.kapk.ApkException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.BitSet
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.CancellationException

class PackagedLanguageScannerTest {
  private val app = LocaleResourceTable.ResourceType("pkg", 1)
  private val shared = LocaleResourceTable.ResourceType("lib", 1)

  @Test
  fun mergesDefaultKeysAcrossSplitsWithoutLanguageFallbackOrPackageCollisions() {
    val index = LanguageCoverageIndex()
    index.add(
      LocaleResourceTable.Table(
        setOf("fr", "it"),
        mapOf(
          "" to mapOf(app to ids(1, 2, 3)),
          "fr" to mapOf(app to ids(1, 2, 3))
        )
      )
    )
    index.add(
      LocaleResourceTable.Table(
        setOf("fr", "fr-CA"),
        mapOf(
          "" to mapOf(app to ids(1, 3), shared to ids(1, 2)),
          "fr" to mapOf(app to ids(2, 4)),
          "fr-CA" to mapOf(shared to ids(1))
        )
      )
    )
    index.declare("fr")
    index.declare("de")
    assertEquals(
      PackagedLanguageCoverage(
        5,
        1,
        listOf(PackagedLanguageRow("fr", 3), PackagedLanguageRow("fr-CA", 1), PackagedLanguageRow("it", 0), PackagedLanguageRow("de", null)),
        false,
        false
      ),
      index.finish {}
    )
  }

  @Test
  fun explicitDefaultLocaleOverridesCountEvenWhenItsLanguageRowIsMerged() {
    val index = LanguageCoverageIndex()
    index.declare("en-US")
    index.declareDefault("en-US")
    index.add(
      LocaleResourceTable.Table(
        setOf("en-US", "de"),
        mapOf(
          "" to mapOf(app to ids(1, 2, 3)),
          "en-US" to mapOf(app to ids(1)),
          "de" to mapOf(app to ids(2, 4))
        )
      )
    )
    val result = index.finish {}
    assertEquals(1, result.defaultOnlyStringCount)
    assertEquals(2, result.coverageStringCount)
    assertEquals(listOf(PackagedLanguageRow("de", 1)), result.languages)
  }

  @Test
  fun readsOnlyTheTypedApplicationScopedConfigReference() {
    val writer = XmlFixture()
    writer.namespace("android", ANDROID)
    val root = writer.child(null, "manifest")
    fun ref(id: Int) = XmlValue(TypedValue.TYPE_REFERENCE, id)
    root.attr(ANDROID, "localeConfig", -1, null, ref(1))
    root.child(null, "application").apply {
      attr(null, "localeConfig", -1, null, ref(2))
      attr(ANDROID, "localeConfig", android.R.attr.localeConfig, null, ref(3))
      child(null, "activity").apply {
        attr(ANDROID, "localeConfig", -1, null, ref(4))
      }
    }
    assertEquals(3, PackagedLocaleXml.configReference(writer.toByteArray()))
  }

  @Test
  fun canonicalizesDeclaredLanguagesAndRejectsMalformedConfigs() {
    val writer = XmlFixture()
    writer.namespace("android", ANDROID)
    val root = writer.child(null, "locale-config")
    root.attr(ANDROID, "defaultLocale", android.R.attr.defaultLocale, null, XmlValue.text("pt-br"))
    for (tag in listOf("pt-BR", "in-ID", "id-ID", "zh-Hant")) {
      root.child(null, "locale").apply {
        attr(ANDROID, "name", android.R.attr.name, null, XmlValue.text(tag))
      }
    }
    val bytes = writer.toByteArray()
    assertEquals(PackagedLocaleXml.Declarations(setOf("pt-BR", "id-ID", "zh-Hant"), emptySet(), false, "pt-BR"), PackagedLocaleXml.languages(bytes))
    assertFailsWith<IllegalArgumentException> { PackagedLocaleXml.configReference(bytes) }
    assertFailsWith<ApkException> { PackagedLocaleXml.languages(bytes.copyOf(10)) }
    val invalidStride = bytes.copyOf()
    ByteBuffer.wrap(invalidStride).order(ByteOrder.LITTLE_ENDIAN).putInt(12, 0)
    assertFailsWith<ApkException> { PackagedLocaleXml.languages(invalidStride) }
  }

  @Test
  fun missingLocaleNameDoesNotReuseItsNeighbors() {
    val writer = XmlFixture()
    writer.namespace("android", ANDROID)
    val root = writer.child(null, "locale-config")
    for (tag in listOf("de", null, "fr")) {
      root.child(null, "locale").apply {
        if (tag != null) attr(ANDROID, "name", android.R.attr.name, null, XmlValue.text(tag))
      }
    }
    assertEquals(PackagedLocaleXml.Declarations(setOf("de", "fr"), emptySet(), true), PackagedLocaleXml.languages(writer.toByteArray()))
  }

  @Test
  fun unsupportedOrConflictingDefaultLocalesLeaveTheRowsUnmerged() {
    val index = LanguageCoverageIndex().apply { declare("en-US") }
    index.declareDefault("fr")
    val unsupported = index.finish {}
    assertEquals(null, unsupported.defaultLanguageTag)
    assertEquals(listOf(PackagedLanguageRow("en-US", null)), unsupported.languages)
    assertEquals(true, unsupported.declarationsIncomplete)

    val conflicting = LanguageCoverageIndex().apply {
      declare("en-US")
      declare("fr")
      declareDefault("fr")
      declareDefault("en-US")
    }.finish {}
    assertEquals(null, conflicting.defaultLanguageTag)
    assertEquals(listOf(PackagedLanguageRow("en-US", null), PackagedLanguageRow("fr", null)), conflicting.languages)
    assertEquals(true, conflicting.declarationsIncomplete)
  }

  @Test
  fun strippedFrameworkAttributesAndReferencesKeepValidSiblings() {
    val writer = XmlFixture()
    writer.namespace("android", ANDROID)
    val root = writer.child(null, "locale-config")
    fun entry(ns: String?, id: Int, value: XmlValue) {
      root.child(null, "locale").apply {
        attr(ns, "name", id, null, value)
      }
    }
    entry(null, android.R.attr.name, XmlValue.reference(0x7f010005))
    entry(ANDROID, android.R.attr.name, XmlValue.text("invalid_tag"))
    entry(ANDROID, android.R.attr.label, XmlValue.text("de"))
    entry(null, android.R.attr.name, XmlValue.text("ca-ES-VALENCIA"))
    entry(ANDROID, -1, XmlValue.text("zh-Hant"))
    assertEquals(
      PackagedLocaleXml.Declarations(setOf("ca-ES-valencia", "zh-Hant"), setOf(0x7f010005), true),
      PackagedLocaleXml.languages(writer.toByteArray())
    )
  }

  @Test
  fun cancellationIsNotTranslatedIntoAPartialScan() {
    assertFailsWith<CancellationException> {
      PackagedLanguageScanner.scanPaths("test", "sample.apk", emptyList()) { throw CancellationException() }
    }
  }

  private fun ids(vararg ids: Int) = BitSet().apply { ids.forEach(::set) }

  private companion object {
    const val ANDROID = "http://schemas.android.com/apk/res/android"
  }
}
