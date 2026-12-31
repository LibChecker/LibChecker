package com.absinthe.libchecker.data.statistics

import com.absinthe.libchecker.domain.statistics.chart.model.StatisticBundle
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticCalculationKind
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticCalculationSpec
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticComparisonOperator
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticConditionSpec
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticDefinition
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticDexClassQuery
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticEvidence
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticFacetSpec
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticFacetsSpec
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticIconSpec
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticManifestAttributeQuery
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticManifestElement
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticPredicateSpec
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticPredicateValue
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticRemoteManifest
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticStringOperator
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticStringPattern
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticTitleSpec
import com.absinthe.libchecker.domain.statistics.chart.model.targetSdkDefinition
import com.absinthe.libchecker.domain.statistics.chart.usecase.ValidateStatisticCatalogUseCase
import com.absinthe.libchecker.domain.statistics.chart.usecase.ValidateStatisticSvgUseCase
import com.absinthe.libchecker.utils.JsonUtil
import com.absinthe.libchecker.utils.extensions.sha256
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class OfficialStatisticBundleStoreTest {

  @get:Rule
  val temporaryFolder = TemporaryFolder()

  @Test
  fun `installs and reloads a verified official bundle`() {
    val store = createStore()
    val bundleFile = createBundle(VALID_SVG)
    val manifest = manifestFor(bundleFile)

    val installed = store.install(manifest, bundleFile)
    val cached = store.loadCachedStatistics()

    assertEquals(listOf("official.target-sdk-35-plus"), installed.map { it.id })
    assertEquals(installed, cached)
    assertEquals(manifest.bundleSha256, store.currentSha256)
    assertNotNull(cached.single().icon.localPath)
    assertEquals(true, File(checkNotNull(cached.single().icon.localPath)).isFile)
  }

  @Test fun rejectsOlderBundlesAfterRestartAndRemembersIdenticalContentAtANewerVersion() {
    val root = temporaryFolder.newFolder()
    val archive = createBundle(VALID_SVG)
    val store = createStore(root)
    val current = store.install(manifestFor(archive, version = 7), archive)
    store.recordVersion(manifestFor(archive, version = 9))
    val reopened = createStore(root)
    assertEquals(9, reopened.currentVersion)
    assertFailsWith<IllegalStateException> { reopened.install(manifestFor(archive, version = 8), archive) }
    assertEquals(current, reopened.loadCachedStatistics())
  }

  @Test
  fun excessiveNestingIsRejectedBeforeDecodingAndKeepsTheActiveChart() {
    val store = createStore()
    val valid = createBundle(VALID_SVG, "valid.bundle", extra = JsonUtil.json.encodeToString("\\\"[{".repeat(100)))
    val installed = store.install(manifestFor(valid), valid)
    val nested = "[".repeat(65) + "0" + "]".repeat(65)
    val invalid = createBundle(VALID_SVG, "deep.bundle", extra = nested)
    assertFailsWith<IllegalArgumentException> { store.install(manifestFor(invalid, 2), invalid) }
    assertEquals(installed, store.loadCachedStatistics())
    assertEquals(manifestFor(valid).bundleSha256, store.currentSha256)
  }

  @Test
  fun repeatedReadsValidateOnceAndDetectSameSizeAndTimestampEdits() {
    val root = temporaryFolder.newFolder("cache")
    val archive = createBundle(VALID_SVG)
    val installed = createStore(root).install(manifestFor(archive), archive)
    val icon = File(checkNotNull(installed.single().icon.localPath))
    var catalogs = 0
    var svgs = 0
    val store = OfficialStatisticBundleStore(
      root,
      checkCatalog = {
        catalogs++
        ValidateStatisticCatalogUseCase()(it)
      },
      checkSvg = {
        svgs++
        ValidateStatisticSvgUseCase()(it)
      }
    )
    repeat(20) { assertEquals(installed, store.readCurrent()) }
    assertEquals(1, catalogs)
    assertEquals(1, svgs)

    fun File.replaceInPlace(from: String, to: String) {
      val size = length()
      val time = lastModified()
      writeText(readText().replace(from, to))
      assertEquals(size, length())
      assertTrue(setLastModified(time))
    }
    icon.replaceInPlace("<path", "<evil")
    assertNull(store.readCurrent())
    assertEquals(2, svgs)
    icon.replaceInPlace("<evil", "<path")
    assertEquals(installed, store.readCurrent())
    val catalog = File(icon.parentFile?.parentFile, "catalog.json")
    catalog.replaceInPlace("Target SDK 35+", "Target SDK 36+")
    assertEquals("Target SDK 36+", store.loadCachedStatistics().single().title.translations["en"])
  }

  @Test
  fun onlyPublishedDirectoriesSupplyIconPathsEvenWhenDigestsMatch() {
    val root = temporaryFolder.newFolder("cache")
    val store = createStore(root)
    val archive = createBundle(VALID_SVG)
    val manifest = manifestFor(archive)
    val first = store.install(manifest, archive)
    val second = store.install(manifest, archive)
    assertTrue(first.single().icon.localPath != second.single().icon.localPath)
    assertEquals(second, store.readCurrent(manifest.bundleSha256))
    assertNull(store.readCurrent("0".repeat(64)))
    assertTrue(File(root, "current.tmp").mkdir())
    assertFailsWith<IOException> { store.install(manifest, archive) }
    assertSame(second, store.readCurrent())
    File(root, "current").writeText(manifest.bundleSha256)
    assertEquals(first, store.readCurrent())
  }

  @Test
  fun `installs multiple icons sharing one directory`() {
    val store = createStore()
    val bundleFile = createBundle(VALID_SVG, includeSecondIcon = true)

    val installed = store.install(manifestFor(bundleFile), bundleFile)

    assertEquals(
      listOf("official.target-sdk-35-plus", "official.target-sdk-36-plus"),
      installed.map { it.id }
    )
    assertTrue(installed.all { File(checkNotNull(it.icon.localPath)).isFile })
  }

  @Test
  fun `installs and reloads a recursive artifact condition`() {
    val definition = officialDefinition().copy(
      id = "official.artifact-evidence",
      calculation = StatisticCalculationSpec(
        kind = StatisticCalculationKind.PREDICATE,
        predicate = StatisticPredicateSpec(
          condition = StatisticConditionSpec(
            any = listOf(
              StatisticConditionSpec(
                evidence = StatisticEvidence.DEX_CLASS,
                operator = StatisticComparisonOperator.CONTAINS_ANY,
                value = StatisticPredicateValue(
                  dexClasses = listOf(
                    StatisticDexClassQuery(
                      name = StatisticStringPattern(
                        operator = StatisticStringOperator.STARTS_WITH,
                        value = "Lcom/example/"
                      )
                    )
                  )
                )
              ),
              StatisticConditionSpec(
                evidence = StatisticEvidence.MANIFEST_RECEIVER_ACTION,
                operator = StatisticComparisonOperator.CONTAINS_ANY,
                value = StatisticPredicateValue(strings = listOf("com.example.ACTION"))
              )
            )
          ),
          matchedTitle = StatisticTitleSpec(translations = mapOf("en" to "Matched")),
          unmatchedTitle = StatisticTitleSpec(translations = mapOf("en" to "Other"))
        )
      )
    )
    val store = createStore()
    val bundleFile = createBundle(VALID_SVG, definition = definition)

    val installed = store.install(manifestFor(bundleFile), bundleFile)
    val cached = store.loadCachedStatistics()

    assertEquals(listOf("official.artifact-evidence"), installed.map { it.id })
    assertNotNull(cached.single().calculation.predicate?.condition?.any)
  }

  @Test
  fun `installs and reloads an ordered facets calculation`() {
    val definition = officialDefinition().copy(
      id = "official.capabilities",
      calculation = StatisticCalculationSpec(
        kind = StatisticCalculationKind.FACETS,
        facets = StatisticFacetsSpec(
          matchedTitle = StatisticTitleSpec(translations = mapOf("en" to "Matched")),
          unmatchedTitle = StatisticTitleSpec(translations = mapOf("en" to "Other")),
          items = listOf(
            StatisticFacetSpec(
              id = "voip-service-kit",
              title = StatisticTitleSpec(translations = mapOf("en" to "VoIP Service Kit")),
              shortTitle = StatisticTitleSpec(translations = mapOf("en" to "VoIP")),
              condition = StatisticConditionSpec(
                evidence = StatisticEvidence.DEX_CLASS,
                operator = StatisticComparisonOperator.CONTAINS_ANY,
                value = StatisticPredicateValue(
                  dexClasses = listOf(
                    StatisticDexClassQuery(
                      name = StatisticStringPattern(
                        operator = StatisticStringOperator.STARTS_WITH,
                        value = "Lcom/voip/service/"
                      )
                    )
                  )
                )
              )
            )
          )
        )
      )
    )
    val store = createStore()
    val bundleFile = createBundle(VALID_SVG, definition = definition)

    val installed = store.install(manifestFor(bundleFile), bundleFile)
    val cached = store.loadCachedStatistics()

    assertEquals(listOf("official.capabilities"), installed.map { it.id })
    val cachedFacet = cached.single().calculation.facets?.items?.single()
    assertEquals("voip-service-kit", cachedFacet?.id)
    assertEquals("VoIP", cachedFacet?.shortTitle?.translations?.get("en"))
  }

  @Test
  fun `installs and reloads a manifest attribute condition`() {
    val attribute = StatisticManifestAttributeQuery(
      element = StatisticManifestElement.APPLICATION,
      name = "android:enableOnBackInvokedCallback",
      boolean = true
    )
    val definition = officialDefinition().copy(
      id = "official.predictive-back-gesture",
      calculation = StatisticCalculationSpec(
        kind = StatisticCalculationKind.PREDICATE,
        predicate = StatisticPredicateSpec(
          evidence = StatisticEvidence.MANIFEST_ATTRIBUTE,
          operator = StatisticComparisonOperator.EQUAL,
          value = StatisticPredicateValue(manifestAttribute = attribute),
          matchedTitle = StatisticTitleSpec(translations = mapOf("en" to "Enabled")),
          unmatchedTitle = StatisticTitleSpec(translations = mapOf("en" to "Not enabled"))
        )
      )
    )
    val store = createStore()
    val bundleFile = createBundle(VALID_SVG, definition = definition)

    val installed = store.install(manifestFor(bundleFile), bundleFile)
    val cached = store.loadCachedStatistics()

    assertEquals(listOf("official.predictive-back-gesture"), installed.map { it.id })
    assertEquals(attribute, cached.single().calculation.predicate?.value?.manifestAttribute)
  }

  @Test
  fun `rejects a digest mismatch`() {
    val store = createStore()
    val bundleFile = createBundle(VALID_SVG)
    val manifest = manifestFor(bundleFile).copy(bundleSha256 = "0".repeat(64))

    assertFailsWith<IllegalStateException> {
      store.install(manifest, bundleFile)
    }
    assertEquals(null, store.currentSha256)
  }

  @Test
  fun `invalid SVG does not replace the current bundle`() {
    val store = createStore()
    val validBundle = createBundle(VALID_SVG, "valid.bundle")
    val validManifest = manifestFor(validBundle)
    store.install(validManifest, validBundle)
    val invalidBundle = createBundle(INVALID_SVG, "invalid.bundle")

    assertFailsWith<IllegalStateException> {
      store.install(manifestFor(invalidBundle, version = 2), invalidBundle)
    }

    assertEquals(validManifest.bundleSha256, store.currentSha256)
    assertEquals(listOf("official.target-sdk-35-plus"), store.loadCachedStatistics().map { it.id })
  }

  @Test
  fun `accepts exact size limit and rejects one extra byte without replacing bundle`() {
    val store = createStore()
    val exactSvg = VALID_SVG.padEnd(ValidateStatisticSvgUseCase.MAX_SVG_BYTES, ' ')
    val validBundle = createBundle(exactSvg, "exact.bundle")
    val manifest = manifestFor(validBundle)
    store.install(manifest, validBundle)
    val oversizedBundle = createBundle("$exactSvg ", "oversized.bundle")

    val failure = assertFailsWith<IllegalStateException> {
      store.install(manifestFor(oversizedBundle, version = 2), oversizedBundle)
    }

    assertEquals("Chart bundle entry is too large", failure.message)
    assertEquals(manifest.bundleSha256, store.currentSha256)
    assertEquals(listOf("official.target-sdk-35-plus"), store.loadCachedStatistics().map { it.id })
  }

  @Test
  fun `open chart keeps its icon until the next process opens the cache`() {
    val directory = temporaryFolder.newFolder("cache")
    val store = createStore(directory)
    val first = createBundle(VALID_SVG, "first.bundle")
    val oldIcon = File(checkNotNull(store.install(manifestFor(first), first).single().icon.localPath))
    val second = createBundle(VALID_SVG, "second.bundle", includeSecondIcon = true)

    val current = store.install(manifestFor(second), second)

    assertEquals(VALID_SVG, oldIcon.readText())
    assertEquals(current, createStore(directory).loadCachedStatistics())
    assertFalse(oldIcon.exists())
    assertTrue(current.all { File(checkNotNull(it.icon.localPath)).isFile })
  }

  private fun createStore(directory: File = temporaryFolder.newFolder("store-${System.nanoTime()}")) = OfficialStatisticBundleStore(
    rootDirectory = directory,
    validateCatalog = ValidateStatisticCatalogUseCase(),
    validateSvg = ValidateStatisticSvgUseCase()
  )

  private fun createBundle(
    svg: String,
    name: String = "chart.bundle",
    includeSecondIcon: Boolean = false,
    definition: StatisticDefinition = officialDefinition(),
    extra: String? = null
  ): File {
    val file = temporaryFolder.newFile(name)
    val definitions = buildList {
      add(definition)
      if (includeSecondIcon) {
        add(
          officialDefinition().copy(
            id = "official.target-sdk-36-plus",
            icon = StatisticIconSpec(asset = "icons/android-16.svg")
          )
        )
      }
    }
    val catalog = JsonUtil.toJson(StatisticBundle(1, definitions))
      .orEmpty()
      .let { if (extra == null) it else """{"extra":$extra,${it.drop(1)}""" }
      .encodeToByteArray()
    ZipOutputStream(file.outputStream()).use { output ->
      output.putNextEntry(ZipEntry("catalog.json"))
      output.write(catalog)
      output.closeEntry()
      output.putNextEntry(ZipEntry("icons/android-15.svg"))
      output.write(svg.encodeToByteArray())
      output.closeEntry()
      if (includeSecondIcon) {
        output.putNextEntry(ZipEntry("icons/android-16.svg"))
        output.write(svg.encodeToByteArray())
        output.closeEntry()
      }
    }
    return file
  }

  private fun manifestFor(
    bundle: File,
    version: Int = 1
  ) = StatisticRemoteManifest(
    schemaVersion = 1,
    bundleVersion = version,
    bundleSha256 = bundle.readBytes().sha256().lowercase(),
    bundleSize = bundle.length(),
    minimumAppVersionCode = 0
  )

  private fun officialDefinition() = targetSdkDefinition("Modern", "Legacy")

  private companion object {
    const val VALID_SVG = """
      <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24">
        <path fill="#000000" d="M4 20V10h4v10H4Z"/>
      </svg>
    """
    const val INVALID_SVG = """
      <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24">
        <script>run()</script>
      </svg>
    """
  }
}
