package com.absinthe.libchecker.domain.app.detail.insight

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import com.absinthe.libchecker.compat.ZipFileCompat
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import pxb.android.Res_value
import pxb.android.axml.AxmlWriter

class LibraryInsightFeatureTest {

  @get:Rule
  val temporaryFolder = TemporaryFolder()

  private val validator = LibraryInsightDefinitionValidator()

  @Test
  fun `archive field is unique across base and splits`() = runBlocking {
    val definition = headerDefinition()
    assertTrue(validator.isValid(definition, ANDROIDX_SDK_ID, ANDROIDX_LIBRARY_UUID))
    val first = "X1.5\u0000".toByteArray()
    val second = "X1.16\u0000".toByteArray()
    val info = packageInfoWithEntries(mapOf("header" to first), mapOf("header" to first))
    val engine = LibraryInsightProbeEngine()
    val repository = FakeLibraryInsightRepository(
      catalog(ANDROIDX_DEFINITION_PATH, ANDROIDX_SDK_ID, ANDROIDX_LIBRARY_UUID),
      definition,
      ANDROIDX_DEFINITION_PATH,
      lookupDocuments = emptyMap()
    )
    val resolve = ResolveLibraryInsightUseCase(repository, validator, engine) { null }
    val content = resolve(ANDROIDX_LIBRARY_UUID, info, "en") as LibraryInsightResult.Content
    assertEquals(listOf("1.5"), content.content.summary.single().values)
    val split = File(info.applicationInfo!!.splitSourceDirs!!.single())
    ZipOutputStream(split.outputStream()).use { zip ->
      zip.manifest("feature")
      zip.putNextEntry(ZipEntry("header"))
      zip.write(second)
    }
    assertEquals(LibraryInsightResult.NotSupported, resolve(ANDROIDX_LIBRARY_UUID, info, "en"))
  }

  @Test
  fun `archive field rejects native directories and unsafe definitions`() = runBlocking {
    val definition = headerDefinition()
    val info = packageInfoWithEntries()
    info.applicationInfo!!.nativeLibraryDir = temporaryFolder.root.path
    temporaryFolder.newFile("header").writeText("X1.5\u0000")
    assertFalse(LibraryInsightProbeEngine().probe(info, definition).evidenceFound)
    val probe = definition.probes.single()
    listOf(
      probe.copy(source = probe.source.copy(container = LibraryInsightDefinition.Container("unityfs", "../member"))),
      probe.copy(source = probe.source.copy(fileName = "header")),
      probe.copy(captures = listOf(probe.captures.single().copy(maxResults = 1)))
    ).forEach {
      assertFalse(validator.isValid(definition.copy(probes = listOf(it)), ANDROIDX_SDK_ID, ANDROIDX_LIBRARY_UUID))
    }
  }

  @Test
  fun `native filename trigger requires package evidence and hides conflicts`() = runBlocking {
    val catalog = catalog(ANDROIDX_DEFINITION_PATH, ANDROIDX_SDK_ID, ANDROIDX_LIBRARY_UUID)
    val names = listOf("libruntime.so")
    val entry = catalog.entries.single().copy(nativeLibraryNames = names)
    val repo = FakeLibraryInsightRepository(
      catalog.copy(entries = listOf(entry)),
      headerDefinition().copy(nativeLibraryNames = names),
      ANDROIDX_DEFINITION_PATH,
      lookupDocuments = emptyMap()
    )
    val resolve = ResolveLibraryInsightUseCase(repo, validator, LibraryInsightProbeEngine()) { null }
    val info = packageInfoWithEntries(splitEntries = mapOf("header" to "X1.5\u0000".toByteArray()))
    for (name in listOf("LIBruntime.so", "path/libruntime.so", "other.so")) {
      assertEquals(LibraryInsightResult.NotSupported, resolve.resolveNativeLibrary(name, info, "en"))
    }
    assertTrue(repo.requestedDefinitionPaths.isEmpty())
    val content = resolve.resolveNativeLibrary(names.single(), info, "en") as LibraryInsightResult.Content
    assertEquals(listOf("1.5"), content.content.summary.single().values)
    assertEquals(listOf(ANDROIDX_DEFINITION_PATH), repo.requestedDefinitionPaths)

    ZipOutputStream(File(info.applicationInfo!!.sourceDir).outputStream()).use { zip ->
      zip.manifest()
      zip.putNextEntry(ZipEntry("header"))
      zip.write("X2.0\u0000".toByteArray())
    }
    assertEquals(LibraryInsightResult.NotSupported, resolve.resolveNativeLibrary(names.single(), info, "en"))
  }

  @Test
  fun `filename match alone and inconsistent metadata never show details`() = runBlocking {
    val catalog = catalog(ANDROIDX_DEFINITION_PATH, ANDROIDX_SDK_ID, ANDROIDX_LIBRARY_UUID)
    val names = listOf("libruntime.so")
    val entry = catalog.entries.single().copy(nativeLibraryNames = names)
    val definition = headerDefinition().copy(nativeLibraryNames = names)
    for (invalid in listOf("../runtime.so", "lib*.so", "libruntime", "part/inner.so")) {
      assertFalse(validator.isValid(catalog.copy(entries = listOf(entry.copy(nativeLibraryNames = listOf(invalid))))))
    }
    assertFalse(validator.isValid(definition, entry.copy(nativeLibraryNames = listOf("other.so"))))
    val repo = FakeLibraryInsightRepository(
      catalog.copy(entries = listOf(entry)),
      definition,
      ANDROIDX_DEFINITION_PATH,
      lookupDocuments = emptyMap()
    )
    val resolve = ResolveLibraryInsightUseCase(repo, validator, LibraryInsightProbeEngine()) { null }
    val info = packageInfoWithEntries(baseEntries = mapOf("nested/header" to byteArrayOf(1)))
    assertEquals(LibraryInsightResult.NotSupported, resolve.resolveNativeLibrary(names.single(), info, "en"))
    assertEquals(listOf(ANDROIDX_DEFINITION_PATH), repo.requestedDefinitionPaths)
  }

  private fun headerDefinition(): LibraryInsightDefinition {
    val base = version2Definition("header", "ascii_z", "binary_header")
    val probe = base.probes.single()
    val layout = LibraryInsightDefinition.Layout(1, listOf(LibraryInsightDefinition.Check("u8@0", "eq", "88")))
    return base.copy(
      schemaVersion = 3,
      probes = listOf(
        probe.copy(
          source = probe.source.copy(operator = "archive_entry", fileName = null),
          reader = probe.reader.copy(layouts = listOf(layout)),
          captures = listOf(probe.captures.single().copy(formats = listOf("#.#")))
        )
      ),
      presentation = base.presentation.copy(summary = base.presentation.summary.map { it.copy(requireUnique = true) })
    )
  }

  @Test
  fun `accepts the supported catalog and definition contract`() {
    assertTrue(validator.isValid(catalog()))
    assertTrue(validator.isValid(definition(), SDK_ID, LIBRARY_UUID))
  }

  @Test
  fun `accepts the bounded version 2 capture contract`() {
    assertTrue(
      validator.isValid(
        version2Definition(
          archivePath = ANDROIDX_VERSION_PATH,
          captureType = LibraryInsightDefinitionValidator.CAPTURE_SEMVER
        ),
        ANDROIDX_SDK_ID,
        ANDROIDX_LIBRARY_UUID
      )
    )
  }

  @Test
  fun `rejects catalog paths outside the versioned SDK details layout`() {
    val invalidPaths = listOf(
      "sdk-details/sdks/flutter/definition.json?raw=1",
      "sdk-details/sdks/flutter/definition.json#fragment",
      "sdk-details/sdks/%2e%2e/definition.json",
      "sdk-details/sdks/flutter/custom.json",
      "sdk-details/../secret.json"
    )

    invalidPaths.forEach { path ->
      assertFalse(validator.isValid(catalog(definitionPath = path)), message = path)
    }
  }

  @Test
  fun `probes matching evidence from split APKs`() = runBlocking {
    val packageInfo = packageInfoWithEngine(
      "\u0000$ENGINE_REVISION\u00003.22.1 (stable)\u0000"
    )

    val result = LibraryInsightProbeEngine().probe(packageInfo, definition())

    assertTrue(result.evidenceFound)
    assertEquals(listOf(ENGINE_REVISION), result.values["engine_revisions"])
    assertEquals(listOf("3.22.1"), result.values["dart_versions"])
  }

  @Test
  fun ignoresForeignAndBrokenSplitsWithoutLosingValidEvidence() = runBlocking {
    val info = packageInfoWithEngine(ENGINE_REVISION)
    val foreign = temporaryFolder.newFile("a.apk")
    ZipOutputStream(foreign.outputStream()).use { zip ->
      zip.manifest("foreign", "other.app")
      zip.putNextEntry(ZipEntry(ENGINE_ARCHIVE_PATH))
      zip.write("1".repeat(40).toByteArray())
    }
    val app = checkNotNull(info.applicationInfo)
    app.splitSourceDirs = arrayOf(foreign.path, temporaryFolder.newFile("broken.apk").path, app.splitSourceDirs!!.single())
    val result = LibraryInsightProbeEngine().probe(info, definition(), installed = false)
    assertEquals(listOf(ENGINE_REVISION), result.values["engine_revisions"])
  }

  @Test
  fun boundedProbeKeepsDeclaredSplitOrder() = runBlocking {
    val info = packageInfoWithEngine(ENGINE_REVISION)
    val earlierName = temporaryFolder.newFile("a.apk")
    ZipOutputStream(earlierName.outputStream()).use { zip ->
      zip.manifest("extra")
      zip.putNextEntry(ZipEntry(ENGINE_ARCHIVE_PATH))
      zip.write("1".repeat(40).toByteArray())
    }
    val app = checkNotNull(info.applicationInfo)
    app.splitSourceDirs = arrayOf(app.splitSourceDirs!!.single(), earlierName.path)
    val definition = definition()
    val probe = definition.probes.single()
    val bounded = probe.copy(captures = listOf(probe.captures.first().copy(maxResults = 1)))
    val result = LibraryInsightProbeEngine().probe(info, definition.copy(probes = listOf(bounded)))
    assertEquals(listOf(ENGINE_REVISION), result.values["engine_revisions"])
  }

  @Test
  fun sharedOutputKeepsEarlierProbePriorityAcrossSplits() = runBlocking {
    val info = packageInfoWithEntries(
      mapOf("fallback" to "1".repeat(40).toByteArray()),
      mapOf(ENGINE_ARCHIVE_PATH to ENGINE_REVISION.toByteArray())
    )
    val definition = definition()
    val probe = definition.probes.single()
    val first = probe.copy(captures = listOf(probe.captures.first().copy(maxResults = 1)))
    val second = first.copy(id = "fallback", source = first.source.copy(archivePaths = listOf("fallback")))
    val result = LibraryInsightProbeEngine().probe(info, definition.copy(probes = listOf(first, second)))
    assertEquals(listOf(ENGINE_REVISION), result.values["engine_revisions"])
  }

  @Test
  fun independentProbesShareEachArchive() = runBlocking {
    val info = packageInfoWithEngine("$ENGINE_REVISION 3.22.1 (stable)")
    val definition = definition()
    val probe = definition.probes.single()
    val probes = probe.captures.map { capture -> probe.copy(id = capture.output, captures = listOf(capture)) }
    val opened = mutableListOf<String>()
    val engine = LibraryInsightProbeEngine { file ->
      opened += file.name
      ZipFileCompat(file)
    }
    val result = engine.probe(info, definition.copy(probes = probes))
    assertEquals(listOf(ENGINE_REVISION), result.values["engine_revisions"])
    assertEquals(listOf("3.22.1"), result.values["dart_versions"])
    assertEquals(listOf("base.apk", "split_config.arm64_v8a.apk"), opened)
  }

  @Test
  fun `reuses probes until the split or capture definition changes`() = runBlocking {
    val otherRevision = "1".repeat(40)
    val packageInfo = packageInfoWithEngine("\u0000$ENGINE_REVISION\u0000$otherRevision\u0000")
    val engine = LibraryInsightProbeEngine()
    val definition = definition()
    val first = engine.probe(packageInfo, definition)
    assertSame(first, engine.probe(packageInfo, definition))
    val limited = definition.copy(
      probes = definition.probes.map { probe ->
        probe.copy(captures = probe.captures.map { it.copy(maxResults = 1) })
      }
    )
    assertEquals(listOf(ENGINE_REVISION), engine.probe(packageInfo, limited).values["engine_revisions"])

    val split = File(packageInfo.applicationInfo!!.splitSourceDirs!!.single())
    ZipOutputStream(split.outputStream()).use { output ->
      output.manifest("feature")
      output.putNextEntry(ZipEntry(ENGINE_ARCHIVE_PATH))
      output.write("\u0000$otherRevision\u0000".toByteArray())
      output.closeEntry()
    }
    assertEquals(listOf(otherRevision), engine.probe(packageInfo, definition).values["engine_revisions"])
  }

  @Test
  fun `invalidates probes when a direct native library appears changes or disappears`() = runBlocking {
    val packageInfo = packageInfoWithEngine("\u0000$ENGINE_REVISION\u0000")
    val directory = temporaryFolder.newFolder()
    packageInfo.applicationInfo!!.nativeLibraryDir = directory.path
    val engine = LibraryInsightProbeEngine()
    val definition = definition()
    assertEquals(listOf(ENGINE_REVISION), engine.probe(packageInfo, definition).values["engine_revisions"])
    val directFile = File(directory, "libflutter.so")
    directFile.writeText("\u0000${"1".repeat(40)}\u0000")
    assertEquals(listOf("1".repeat(40)), engine.probe(packageInfo, definition).values["engine_revisions"])
    val previousModified = directFile.lastModified()
    directFile.writeText("\u0000${"2".repeat(40)}\u0000")
    assertTrue(directFile.setLastModified(previousModified + 2000))
    assertEquals(listOf("2".repeat(40)), engine.probe(packageInfo, definition).values["engine_revisions"])
    assertTrue(directFile.delete())
    assertEquals(listOf(ENGINE_REVISION), engine.probe(packageInfo, definition).values["engine_revisions"])
  }

  @Test
  fun `probes a plain AndroidX semantic version from a split APK`() = runBlocking {
    val packageInfo = packageInfoWithEntries(
      splitEntries = mapOf(
        ANDROIDX_VERSION_PATH to "1.13.0-alpha01\n".toByteArray()
      )
    )

    val result = LibraryInsightProbeEngine().probe(
      packageInfo,
      version2Definition(
        archivePath = ANDROIDX_VERSION_PATH,
        captureType = LibraryInsightDefinitionValidator.CAPTURE_SEMVER
      )
    )

    assertTrue(result.evidenceFound)
    assertEquals(listOf("1.13.0-alpha01"), result.values["versions"])
  }

  @Test
  fun `does not capture a semantic version truncated by the reader limit`() = runBlocking {
    val packageInfo = packageInfoWithEntries(
      baseEntries = mapOf(
        ANDROIDX_VERSION_PATH to "1.13.0x\u0000".toByteArray()
      )
    )

    val result = LibraryInsightProbeEngine().probe(
      packageInfo,
      version2Definition(
        archivePath = ANDROIDX_VERSION_PATH,
        captureType = LibraryInsightDefinitionValidator.CAPTURE_SEMVER,
        maxBytesPerFile = "1.13.0".length.toLong()
      )
    )

    assertTrue(result.evidenceFound)
    assertTrue(result.values["versions"].isNullOrEmpty())
  }

  @Test
  fun `captures a semantic version ending exactly at EOF`() = runBlocking {
    val packageInfo = packageInfoWithEntries(
      baseEntries = mapOf(
        ANDROIDX_VERSION_PATH to "1.13.0".toByteArray()
      )
    )

    val result = LibraryInsightProbeEngine().probe(
      packageInfo,
      version2Definition(
        archivePath = ANDROIDX_VERSION_PATH,
        captureType = LibraryInsightDefinitionValidator.CAPTURE_SEMVER,
        maxBytesPerFile = "1.13.0".length.toLong()
      )
    )

    assertEquals(listOf("1.13.0"), result.values["versions"])
  }

  @Test
  fun `probes a literal-prefixed version from bounded DEX entries`() = runBlocking {
    val packageInfo = packageInfoWithEntries(
      baseEntries = mapOf(
        "classes.dex" to "\u0000AndroidXMedia3/1.10.1\u0000".toByteArray()
      )
    )

    val result = LibraryInsightProbeEngine().probe(
      packageInfo,
      version2Definition(
        archivePath = "classes.dex",
        captureType = LibraryInsightDefinitionValidator.CAPTURE_PREFIXED_SEMVER,
        prefix = "AndroidXMedia3/"
      )
    )

    assertEquals(listOf("1.10.1"), result.values["versions"])
  }

  @Test
  fun `hashes a complete package entry for remote lookup`() = runBlocking {
    val packageInfo = packageInfoWithEntries(
      baseEntries = mapOf(
        ANDROIDX_TEST_MODULE_PATH to "module".toByteArray()
      )
    )

    val result = LibraryInsightProbeEngine().probe(
      packageInfo,
      version2Definition(
        archivePath = ANDROIDX_TEST_MODULE_PATH,
        captureType = LibraryInsightDefinitionValidator.CAPTURE_SHA256,
        readerOperator = LibraryInsightDefinitionValidator.READER_FILE_SHA256
      )
    )

    assertEquals(listOf(MODULE_SHA256), result.values["versions"])
  }

  @Test
  fun `resolves AndroidX Test fingerprint candidates from remote rules`() = runBlocking {
    val definition = version2Definition(
      archivePath = ANDROIDX_TEST_MODULE_PATH,
      captureType = LibraryInsightDefinitionValidator.CAPTURE_SHA256,
      readerOperator = LibraryInsightDefinitionValidator.READER_FILE_SHA256,
      output = "fingerprints",
      lookups = listOf(
        LibraryInsightDefinition.Lookup(
          input = "fingerprints",
          pathTemplate = ANDROIDX_LOOKUP_PATH,
          expectedField = "sha256",
          itemsField = "fingerprints",
          maxRequests = 4,
          maxItems = 50,
          outputs = listOf(
            LibraryInsightDefinition.Output(
              output = "versions",
              field = "version"
            )
          )
        )
      )
    )
    val repository = FakeLibraryInsightRepository(
      catalog = catalog(
        definitionPath = ANDROIDX_DEFINITION_PATH,
        sdkId = ANDROIDX_SDK_ID,
        libraryUuid = ANDROIDX_LIBRARY_UUID
      ),
      definition = definition,
      definitionPath = ANDROIDX_DEFINITION_PATH,
      lookupDocuments = mapOf(
        ANDROIDX_LOOKUP_PATH to mapOf(
          "fingerprints" to listOf(
            mapOf(
              "sha256" to MODULE_SHA256,
              "version" to "1.7.0"
            ),
            mapOf(
              "sha256" to MODULE_SHA256,
              "version" to "1.7.0-rc01"
            )
          )
        )
      )
    )

    val result = ResolveLibraryInsightUseCase(
      repository = repository,
      validator = validator,
      probeEngine = LibraryInsightProbeEngine(),
      resolveLanguageAndScript = { "zh-Hans" }
    )(
      libraryUuid = ANDROIDX_LIBRARY_UUID,
      packageInfo = packageInfoWithEntries(
        baseEntries = mapOf(
          ANDROIDX_TEST_MODULE_PATH to "module".toByteArray()
        )
      ),
      localeTag = "zh-CN"
    )

    val content = (result as LibraryInsightResult.Content).content
    assertEquals("版本", content.summary.single().label)
    assertEquals(listOf("1.7.0", "1.7.0-rc01"), content.summary.single().values)
    assertEquals(listOf(ANDROIDX_LOOKUP_PATH), repository.requestedLookupPaths)
    assertFalse(repository.requestedLookupPaths.single().contains(MODULE_SHA256))
  }

  @Test
  fun `does not emit a digest for an oversized package entry`() = runBlocking {
    val packageInfo = packageInfoWithEntries(
      baseEntries = mapOf(
        ANDROIDX_TEST_MODULE_PATH to "oversized".toByteArray()
      )
    )

    val result = LibraryInsightProbeEngine().probe(
      packageInfo,
      version2Definition(
        archivePath = ANDROIDX_TEST_MODULE_PATH,
        captureType = LibraryInsightDefinitionValidator.CAPTURE_SHA256,
        readerOperator = LibraryInsightDefinitionValidator.READER_FILE_SHA256,
        maxBytesPerFile = 4
      )
    )

    assertTrue(result.evidenceFound)
    assertTrue(result.values["versions"].isNullOrEmpty())
  }

  @Test
  fun `rejects arbitrary prefixes and invalid reader capture combinations`() {
    assertFalse(
      validator.isValid(
        version2Definition(
          archivePath = ANDROIDX_VERSION_PATH,
          captureType = LibraryInsightDefinitionValidator.CAPTURE_SEMVER,
          prefix = "unexpected"
        ),
        ANDROIDX_SDK_ID,
        ANDROIDX_LIBRARY_UUID
      )
    )
    assertFalse(
      validator.isValid(
        version2Definition(
          archivePath = ANDROIDX_TEST_MODULE_PATH,
          captureType = LibraryInsightDefinitionValidator.CAPTURE_SHA256,
          readerOperator = LibraryInsightDefinitionValidator.READER_FILE_SHA256,
          output = "fingerprints",
          lookups = listOf(
            LibraryInsightDefinition.Lookup(
              input = "fingerprints",
              pathTemplate = "sdk-details/sdks/androidx_test/data/fingerprint/{value}.json",
              expectedField = "sha256",
              itemsField = "fingerprints",
              maxRequests = 1,
              maxItems = 1,
              outputs = listOf(
                LibraryInsightDefinition.Output(
                  output = "versions",
                  field = "version"
                )
              )
            )
          )
        ),
        ANDROIDX_SDK_ID,
        ANDROIDX_LIBRARY_UUID
      )
    )
    assertFalse(
      validator.isValid(
        version2Definition(
          archivePath = ANDROIDX_VERSION_PATH,
          captureType = LibraryInsightDefinitionValidator.CAPTURE_SHA256
        ),
        ANDROIDX_SDK_ID,
        ANDROIDX_LIBRARY_UUID
      )
    )
  }

  @Test
  fun `resolves lookup values and localized presentation fields`() = runBlocking {
    val repository = FakeLibraryInsightRepository(
      catalog = catalog(),
      definition = legacyDefinition(),
      candidate = definition(),
      lookupDocuments = mapOf(
        lookupPath() to mapOf(
          "entries" to listOf(
            mapOf(
              "engine" to ENGINE_REVISION,
              "releases" to listOf(
                mapOf(
                  "flutter" to "3.22.0",
                  "dart" to "3.4.0",
                  "channel" to "stable"
                )
              )
            )
          )
        )
      )
    )
    var supported = false

    val result = ResolveLibraryInsightUseCase(
      repository = repository,
      validator = validator,
      probeEngine = LibraryInsightProbeEngine(),
      resolveLanguageAndScript = { "zh-Hans" }
    )(
      libraryUuid = LIBRARY_UUID,
      packageInfo = packageInfoWithEngine("\u0000$ENGINE_REVISION\u00003.22.1 (stable)\u0000"),
      localeTag = "zh-CN",
      onSupported = { supported = true }
    )

    assertTrue(supported)
    assertEquals(listOf(DEFINITION_PATH, CANDIDATE_PATH), repository.requestedDefinitionPaths)
    assertEquals(listOf(lookupPath()), repository.requestedLookupPaths)
    assertFalse(repository.requestedLookupPaths.single().contains(ENGINE_REVISION))
    val content = (result as LibraryInsightResult.Content).content
    assertEquals("Flutter", content.summary[0].label)
    assertEquals(listOf("3.22.0"), content.summary[0].values)
    assertEquals(listOf("3.22.1", "3.4.0"), content.summary[1].values)
    assertEquals("渠道", content.details[0].label)
    assertEquals(listOf("stable"), content.details[0].values)
  }

  @Test
  fun `prefetches distinct indexes concurrently but applies dependent lookups in order`() = runBlocking {
    val secondPath = "sdk-details/sdks/flutter/data/versions.json"
    val firstLookup = definition().lookups.single()
    val definition = definition().copy(
      schemaVersion = 2,
      lookups = listOf(firstLookup, firstLookup, firstLookup.copy(indexPath = secondPath, input = "flutter_versions"))
    )
    val delegate = FakeLibraryInsightRepository(
      catalog = catalog(),
      definition = definition,
      lookupDocuments = mapOf(
        lookupPath() to mapOf("entries" to listOf(mapOf("engine" to ENGINE_REVISION, "releases" to listOf(mapOf("flutter" to "3.22.0"))))),
        secondPath to mapOf("entries" to listOf(mapOf("engine" to "3.22.0", "releases" to listOf(mapOf("dart" to "3.4.0")))))
      )
    )
    val bothStarted = CompletableDeferred<Unit>()
    val paths = mutableListOf<String>()
    val repository = object : LibraryInsightRepository by delegate {
      override suspend fun getLookup(path: String): RemoteDocumentResult<JsonObject> {
        paths += path
        if (paths.size == 2) bothStarted.complete(Unit)
        bothStarted.await()
        return delegate.getLookup(path)
      }
    }
    val result = withTimeout(5000) {
      ResolveLibraryInsightUseCase(repository, validator, LibraryInsightProbeEngine(), { null })(
        LIBRARY_UUID,
        packageInfoWithEngine("\u0000$ENGINE_REVISION\u0000"),
        "en"
      )
    } as LibraryInsightResult.Content
    assertEquals(listOf(lookupPath(), secondPath), paths)
    assertEquals(listOf(DEFINITION_PATH), delegate.requestedDefinitionPaths)
    assertEquals(listOf("3.22.0"), result.content.summary[0].values)
    assertEquals(listOf("3.4.0"), result.content.summary[1].values)
  }

  @Test
  fun `rejects missing mismatched and unsupported migration candidates without requesting fingerprints`() = runBlocking {
    val packageInfo = packageInfoWithEngine("\u0000$ENGINE_REVISION\u0000")
    for (candidate in listOf(null, definition().copy(sdkId = "other"), definition().copy(schemaVersion = Int.MAX_VALUE), legacyDefinition())) {
      val repository = FakeLibraryInsightRepository(
        catalog = catalog(),
        definition = legacyDefinition(),
        candidate = candidate,
        lookupDocuments = emptyMap()
      )
      val result = ResolveLibraryInsightUseCase(repository, validator, LibraryInsightProbeEngine())(
        LIBRARY_UUID,
        packageInfo,
        "en"
      )
      assertEquals(LibraryInsightResult.Unavailable, result)
      assertEquals(listOf(DEFINITION_PATH, CANDIDATE_PATH), repository.requestedDefinitionPaths)
      assertTrue(repository.requestedLookupPaths.isEmpty())
    }
  }

  @Test
  fun `does not treat a malformed lookup envelope as an item`() = runBlocking {
    val repository = FakeLibraryInsightRepository(
      catalog = catalog(),
      definition = definition(),
      lookupDocuments = mapOf(
        lookupPath() to mapOf(
          "engine" to ENGINE_REVISION,
          "flutter" to "3.22.0"
        )
      )
    )

    val result = ResolveLibraryInsightUseCase(
      repository = repository,
      validator = validator,
      probeEngine = LibraryInsightProbeEngine(),
      resolveLanguageAndScript = { null }
    )(
      libraryUuid = LIBRARY_UUID,
      packageInfo = packageInfoWithEngine("\u0000$ENGINE_REVISION\u0000"),
      localeTag = "en"
    )

    assertEquals(LibraryInsightResult.Unavailable, result)
  }

  private fun packageInfoWithEngine(content: String): PackageInfo {
    val base = createArchive(
      name = "base.apk",
      entries = mapOf("classes.dex" to byteArrayOf(0))
    )
    val split = createArchive(
      name = "split_config.arm64_v8a.apk",
      entries = mapOf(ENGINE_ARCHIVE_PATH to content.toByteArray())
    )
    return PackageInfo().apply {
      packageName = "example.app"
      splitNames = arrayOf("config.arm64_v8a")
      applicationInfo = ApplicationInfo().apply {
        sourceDir = base.path
        splitSourceDirs = arrayOf(split.path)
        enabled = true
      }
    }
  }

  private fun packageInfoWithEntries(
    baseEntries: Map<String, ByteArray> = mapOf("classes.dex" to byteArrayOf(0)),
    splitEntries: Map<String, ByteArray> = emptyMap()
  ): PackageInfo {
    val base = createArchive(
      name = "base.apk",
      entries = baseEntries
    )
    val split = splitEntries.takeIf(Map<String, ByteArray>::isNotEmpty)?.let {
      createArchive(
        name = "split_config.apk",
        entries = it
      )
    }
    return PackageInfo().apply {
      packageName = "example.app"
      if (split != null) {
        splitNames = arrayOf("config")
      }
      applicationInfo = ApplicationInfo().apply {
        sourceDir = base.path
        splitSourceDirs = split?.let { arrayOf(it.path) }
        enabled = true
      }
    }
  }

  private fun ZipOutputStream.manifest(split: String? = null, owner: String = "example.app") {
    val writer = AxmlWriter()
    val root = writer.child(null, "manifest")
    root.attr(null, "package", -1, owner, Res_value.newStringValue(owner))
    if (split != null) root.attr(null, "split", -1, split, Res_value.newStringValue(split))
    root.end()
    writer.end()
    putNextEntry(ZipEntry("AndroidManifest.xml"))
    write(writer.toByteArray())
    closeEntry()
  }

  private fun createArchive(
    name: String,
    entries: Map<String, ByteArray>
  ): File {
    val file = temporaryFolder.newFile(name)
    ZipOutputStream(file.outputStream()).use { output ->
      output.manifest("feature".takeIf { name.startsWith("split") })
      entries.forEach { (entryName, content) ->
        output.putNextEntry(ZipEntry(entryName))
        output.write(content)
        output.closeEntry()
      }
    }
    return file
  }

  private fun catalog(
    definitionPath: String = DEFINITION_PATH,
    sdkId: String = SDK_ID,
    libraryUuid: String = LIBRARY_UUID
  ) = LibraryInsightCatalog(
    schemaVersion = LibraryInsightDefinitionValidator.SUPPORTED_SCHEMA_VERSION,
    entries = listOf(
      LibraryInsightCatalog.Entry(
        sdkId = sdkId,
        libraryUuids = listOf(libraryUuid),
        definition = definitionPath
      )
    )
  )

  private fun definition() = LibraryInsightDefinition(
    schemaVersion = LibraryInsightDefinitionValidator.SUPPORTED_SCHEMA_VERSION,
    sdkId = SDK_ID,
    targetUuids = listOf(LIBRARY_UUID),
    probes = listOf(
      LibraryInsightDefinition.Probe(
        id = "flutter_engine",
        source = LibraryInsightDefinition.Source(
          operator = LibraryInsightDefinitionValidator.SOURCE_PACKAGE_FILE,
          fileName = "libflutter.so",
          archivePaths = listOf(ENGINE_ARCHIVE_PATH)
        ),
        reader = LibraryInsightDefinition.Reader(
          operator = LibraryInsightDefinitionValidator.READER_ASCII_STRINGS,
          maxBytesPerFile = 1024,
          maxTotalBytes = 2048
        ),
        captures = listOf(
          LibraryInsightDefinition.Capture(
            output = "engine_revisions",
            type = LibraryInsightDefinitionValidator.CAPTURE_SHA1,
            maxResults = 2
          ),
          LibraryInsightDefinition.Capture(
            output = "dart_versions",
            type = LibraryInsightDefinitionValidator.CAPTURE_SEMVER_CHANNEL,
            maxResults = 2
          )
        )
      )
    ),
    lookups = listOf(
      LibraryInsightDefinition.Lookup(
        input = "engine_revisions",
        indexPath = LOOKUP_PATH_TEMPLATE,
        entriesField = "entries",
        expectedField = "engine",
        itemsField = "releases",
        maxRequests = 2,
        maxItems = 20,
        outputs = listOf(
          LibraryInsightDefinition.Output(
            output = "flutter_versions",
            field = "flutter"
          ),
          LibraryInsightDefinition.Output(
            output = "dart_versions",
            field = "dart"
          ),
          LibraryInsightDefinition.Output(
            output = "channels",
            field = "channel"
          )
        )
      )
    ),
    presentation = LibraryInsightDefinition.Presentation(
      summary = listOf(
        LibraryInsightDefinition.Field(
          label = mapOf("default" to "Flutter"),
          source = "flutter_versions",
          maxValues = 3
        ),
        LibraryInsightDefinition.Field(
          label = mapOf("default" to "Dart"),
          source = "dart_versions",
          maxValues = 3
        )
      ),
      details = listOf(
        LibraryInsightDefinition.Field(
          label = mapOf(
            "default" to "Channel",
            "zh-Hans" to "渠道"
          ),
          source = "channels",
          maxValues = 3
        )
      )
    )
  )

  private fun version2Definition(
    archivePath: String,
    captureType: String,
    readerOperator: String = LibraryInsightDefinitionValidator.READER_ASCII_STRINGS,
    prefix: String? = null,
    maxBytesPerFile: Long = 1024,
    output: String = "versions",
    lookups: List<LibraryInsightDefinition.Lookup> = emptyList()
  ) = LibraryInsightDefinition(
    schemaVersion = 2,
    sdkId = ANDROIDX_SDK_ID,
    targetUuids = listOf(ANDROIDX_LIBRARY_UUID),
    probes = listOf(
      LibraryInsightDefinition.Probe(
        id = "androidx_version",
        source = LibraryInsightDefinition.Source(
          operator = LibraryInsightDefinitionValidator.SOURCE_PACKAGE_FILE,
          fileName = File(archivePath).name,
          archivePaths = listOf(archivePath)
        ),
        reader = LibraryInsightDefinition.Reader(
          operator = readerOperator,
          maxBytesPerFile = maxBytesPerFile,
          maxTotalBytes = 2048
        ),
        captures = listOf(
          LibraryInsightDefinition.Capture(
            output = output,
            type = captureType,
            prefix = prefix,
            maxResults = 2
          )
        )
      )
    ),
    lookups = lookups,
    presentation = LibraryInsightDefinition.Presentation(
      summary = listOf(
        LibraryInsightDefinition.Field(
          label = mapOf(
            "default" to "Version",
            "zh-Hans" to "版本"
          ),
          source = "versions",
          maxValues = 2
        )
      )
    )
  )

  private fun lookupPath(): String {
    return LOOKUP_PATH_TEMPLATE.replace(
      LibraryInsightDefinitionValidator.VALUE_PLACEHOLDER,
      ENGINE_REVISION
    )
  }

  private fun legacyDefinition(): LibraryInsightDefinition = definition().let { definition ->
    definition.copy(
      lookups = definition.lookups.map {
        it.copy(
          indexPath = null,
          entriesField = null,
          pathTemplate = "sdk-details/sdks/flutter/data/engine/{value}.json"
        )
      }
    )
  }

  private class FakeLibraryInsightRepository(
    private val catalog: LibraryInsightCatalog,
    private val definition: LibraryInsightDefinition,
    private val definitionPath: String = DEFINITION_PATH,
    private val candidate: LibraryInsightDefinition? = null,
    private val lookupDocuments: Map<String, Map<String, Any?>>
  ) : LibraryInsightRepository {

    val requestedLookupPaths = mutableListOf<String>()
    val requestedDefinitionPaths = mutableListOf<String>()

    override suspend fun getCatalog(): RemoteDocumentResult<LibraryInsightCatalog> {
      return RemoteDocumentResult.Success(catalog)
    }

    override suspend fun getDefinition(path: String): RemoteDocumentResult<LibraryInsightDefinition> {
      requestedDefinitionPaths += path
      return if (path == definitionPath) {
        RemoteDocumentResult.Success(definition)
      } else if (path == CANDIDATE_PATH && candidate != null) {
        RemoteDocumentResult.Success(candidate)
      } else {
        RemoteDocumentResult.NotFound
      }
    }

    override suspend fun getLookup(path: String): RemoteDocumentResult<JsonObject> {
      requestedLookupPaths += path
      fun element(value: Any?): JsonElement = when (value) {
        is Map<*, *> -> JsonObject(value.entries.associate { (k, v) -> k as String to element(v) })
        is List<*> -> JsonArray(value.map(::element))
        is String -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        else -> error("Unsupported fixture value $value")
      }
      return lookupDocuments[path]?.let { RemoteDocumentResult.Success(element(it) as JsonObject) }
        ?: RemoteDocumentResult.NotFound
    }
  }

  private companion object {
    const val SDK_ID = "flutter"
    const val LIBRARY_UUID = "AEF9680F-4A43-4EDC-A5B8-8119D23BCD21"
    const val ENGINE_REVISION = "d3ea636dc5d16b56819f3266241e1f708979c233"
    const val ENGINE_ARCHIVE_PATH = "lib/arm64-v8a/libflutter.so"
    const val DEFINITION_PATH = "sdk-details/sdks/flutter/definition.json"
    const val CANDIDATE_PATH = "sdk-details/candidates/flutter/definition.json"
    const val LOOKUP_PATH_TEMPLATE = "sdk-details/sdks/flutter/data/index.json"
    const val ANDROIDX_SDK_ID = "androidx_activity"
    const val ANDROIDX_LIBRARY_UUID = "DF93DF56-63D0-4D3B-AF4B-39CA3C785A18"
    const val ANDROIDX_VERSION_PATH = "META-INF/androidx.activity_activity.version"
    const val ANDROIDX_TEST_MODULE_PATH = "META-INF/androidx.test.core.kotlin_module"
    const val MODULE_SHA256 = "120970d812836f19888625587a4606a5ad23cef31c8684e601771552548fc6b9"
    const val ANDROIDX_DEFINITION_PATH = "sdk-details/sdks/androidx_test/definition.json"
    const val ANDROIDX_LOOKUP_PATH =
      "sdk-details/sdks/androidx_test/data/fingerprints.json"
  }
}
