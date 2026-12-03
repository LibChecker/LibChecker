package com.absinthe.libchecker.utils.apk.locale

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Aapt2LanguageCoverageTest {
  @get:Rule val temporary = TemporaryFolder()
  private val owner = "test.packaged.languages"

  @Test
  fun referencedDefaultLocaleRepresentsUnqualifiedStringsExactlyOnce() {
    val coverage = PackagedLanguageScanner.scanPaths(owner, fixture("default-language").path, emptyList())
    assertEquals("en-US", coverage.defaultLanguageTag)
    assertEquals(3, coverage.defaultStringCount)
    assertEquals(2, coverage.defaultOnlyStringCount)
    assertEquals(1, coverage.coverageStringCount)
    assertFalse(coverage.declarationsIncomplete)
    assertFalse(coverage.incomplete)
    assertEquals(
      listOf(PackagedLanguageRow("en", 1), PackagedLanguageRow("fr", 1), PackagedLanguageRow("it", null)),
      coverage.languages
    )
  }

  @Test
  fun compiledSplitMovesItsExactLocaleFromDeclaredToRankedByCoverage() {
    val base = fixture("base")
    val split = fixture("canada")
    val baseOnly = PackagedLanguageScanner.scanPaths(owner, base.path, emptyList())
    val full = PackagedLanguageScanner.scanPaths(owner, base.path, listOf(split.path))
    assertEquals(3, full.defaultStringCount)
    assertEquals(0, full.defaultOnlyStringCount)
    assertEquals(1, baseOnly.defaultOnlyStringCount)
    assertEquals(2, baseOnly.coverageStringCount)
    assertFalse(full.incomplete)
    assertFalse(full.declarationsIncomplete)
    assertEquals(
      listOf("fr" to 2, "fil-419" to 1, "fr-CA" to 1, "zh-Hant" to 1, "fi" to 0, "it" to null),
      full.languages.map { it.languageTag to it.coveredStringCount }
    )
    assertEquals(
      listOf("fr" to 2, "fil-419" to 1, "zh-Hant" to 1, "fi" to 0, "fr-CA" to null, "it" to null),
      baseOnly.languages.map { it.languageTag to it.coveredStringCount }
    )
    assertFalse(baseOnly.incomplete)
  }

  @Test
  fun strippedLocaleConfigResolvesStringAliasesAcrossAPKsAndMergesVariantCase() {
    val base = fixture("declarations")
    val split = fixture("declaration-split")
    val full = PackagedLanguageScanner.scanPaths(owner, base.path, listOf(split.path))
    assertFalse(full.incomplete)
    assertFalse(full.declarationsIncomplete)
    assertEquals(3, full.defaultStringCount)
    assertEquals(
      listOf(PackagedLanguageRow("ca-ES-valencia", 1), PackagedLanguageRow("fr", null), PackagedLanguageRow("it", null)),
      full.languages
    )
  }

  @Test
  fun absentDeclarationStringDoesNotHideValidSiblingsOrInvalidateCounts() {
    val base = fixture("declarations")
    val partial = PackagedLanguageScanner.scanPaths(owner, base.path, emptyList())
    assertTrue(partial.declarationsIncomplete)
    assertFalse(partial.incomplete)
    assertEquals(2, partial.defaultStringCount)
    assertEquals(listOf(PackagedLanguageRow("ca-ES-valencia", 1), PackagedLanguageRow("it", null)), partial.languages)
  }

  @Test
  fun knownUnreadableSplitIsNotReportedAsMissingTranslation() {
    val base = fixture("base")
    val missing = File(base.parentFile, "unreadable.apk")
    val partial = PackagedLanguageScanner.scanPaths(owner, base.path, listOf(missing.path))
    assertTrue(partial.incomplete)
    assertTrue(partial.languages.any { it.languageTag == "fr" })
  }

  private fun fixture(name: String) = temporary.newFile("$name.apk").also { file ->
    checkNotNull(javaClass.getResourceAsStream("/packaged-languages/$name.zip")).use { input ->
      file.outputStream().use { input.copyTo(it) }
    }
  }
}
