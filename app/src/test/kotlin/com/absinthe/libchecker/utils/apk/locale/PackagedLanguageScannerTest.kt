package com.absinthe.libchecker.utils.apk.locale

import com.absinthe.libchecker.utils.manifest.validateBinaryXml
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.BitSet
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import pxb.android.Res_value
import pxb.android.axml.AxmlWriter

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
    val writer = AxmlWriter()
    writer.ns("android", ANDROID, 1)
    val root = writer.child(null, "manifest")
    fun ref(id: Int) = Res_value(Res_value.TYPE_REFERENCE, id, null, null)
    root.attr(ANDROID, "localeConfig", -1, null, ref(1))
    root.child(null, "application").apply {
      attr(null, "localeConfig", -1, null, ref(2))
      attr(ANDROID, "localeConfig", android.R.attr.localeConfig, null, ref(3))
      child(null, "activity").apply {
        attr(ANDROID, "localeConfig", -1, null, ref(4))
        end()
      }
      end()
    }
    root.end()
    writer.end()
    assertEquals(3, PackagedLocaleXml.configReference(writer.toByteArray()))
  }

  @Test
  fun canonicalizesDeclaredLanguagesAndRejectsMalformedConfigs() {
    val writer = AxmlWriter()
    writer.ns("android", ANDROID, 1)
    val root = writer.child(null, "locale-config")
    root.attr(ANDROID, "defaultLocale", android.R.attr.defaultLocale, null, Res_value.newStringValue("pt-br"))
    for (tag in listOf("pt-BR", "in-ID", "id-ID", "zh-Hant")) {
      root.child(null, "locale").apply {
        attr(ANDROID, "name", android.R.attr.name, null, Res_value.newStringValue(tag))
        end()
      }
    }
    root.end()
    writer.end()
    val bytes = writer.toByteArray()
    assertEquals(PackagedLocaleXml.Declarations(setOf("pt-BR", "id-ID", "zh-Hant"), emptySet(), false, "pt-BR"), PackagedLocaleXml.languages(bytes))
    assertThrows(IllegalArgumentException::class.java) { PackagedLocaleXml.configReference(bytes) }
    assertThrows(IllegalArgumentException::class.java) { validateBinaryXml(bytes.copyOf(10)) }
    val invalidStride = bytes.copyOf()
    ByteBuffer.wrap(invalidStride).order(ByteOrder.LITTLE_ENDIAN).putInt(12, 0)
    assertThrows(IllegalArgumentException::class.java) { validateBinaryXml(invalidStride) }
  }

  @Test
  fun missingLocaleNameDoesNotReuseItsNeighbors() {
    val writer = AxmlWriter()
    writer.ns("android", ANDROID, 1)
    val root = writer.child(null, "locale-config")
    for (tag in listOf("de", null, "fr")) {
      root.child(null, "locale").apply {
        if (tag != null) attr(ANDROID, "name", android.R.attr.name, null, Res_value.newStringValue(tag))
        end()
      }
    }
    root.end()
    writer.end()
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
    val writer = AxmlWriter()
    writer.ns("android", ANDROID, 1)
    val root = writer.child(null, "locale-config")
    fun entry(ns: String?, id: Int, value: Res_value) {
      root.child(null, "locale").apply {
        attr(ns, "name", id, null, value)
        end()
      }
    }
    entry(null, android.R.attr.name, Res_value.newReference(0x7f010005))
    entry(ANDROID, android.R.attr.name, Res_value.newStringValue("invalid_tag"))
    entry(ANDROID, android.R.attr.label, Res_value.newStringValue("de"))
    entry(null, android.R.attr.name, Res_value.newStringValue("ca-ES-VALENCIA"))
    entry(ANDROID, -1, Res_value.newStringValue("zh-Hant"))
    root.end()
    writer.end()
    assertEquals(
      PackagedLocaleXml.Declarations(setOf("ca-ES-valencia", "zh-Hant"), setOf(0x7f010005), true),
      PackagedLocaleXml.languages(writer.toByteArray())
    )
  }

  @Test
  fun cancellationIsNotTranslatedIntoAPartialScan() {
    assertThrows(CancellationException::class.java) {
      PackagedLanguageScanner.scanPaths("test", "sample.apk", emptyList()) { throw CancellationException() }
    }
  }

  private fun ids(vararg ids: Int) = BitSet().apply { ids.forEach(::set) }

  private companion object {
    const val ANDROID = "http://schemas.android.com/apk/res/android"
  }
}
