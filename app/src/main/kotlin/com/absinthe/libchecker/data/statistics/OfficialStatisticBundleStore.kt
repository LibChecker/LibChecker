package com.absinthe.libchecker.data.statistics

import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.domain.statistics.chart.model.STATISTIC_SCHEMA_VERSION
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticBundle
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticDefinition
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticRemoteManifest
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticSource
import com.absinthe.libchecker.domain.statistics.chart.usecase.ValidateStatisticCatalogUseCase
import com.absinthe.libchecker.domain.statistics.chart.usecase.ValidateStatisticSvgUseCase
import com.absinthe.libchecker.utils.JsonUtil
import com.absinthe.libchecker.utils.copyToLimited
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.requireBoundedJsonDepth
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.zip.ZipEntry
import kotlin.uuid.Uuid
import okio.Buffer
import okio.ByteString.Companion.toByteString
import okio.HashingSink
import okio.blackholeSink
import okio.buffer
import okio.source

class OfficialStatisticBundleStore internal constructor(
  private val rootDirectory: File,
  private val checkCatalog: (StatisticBundle) -> List<String>,
  private val checkSvg: (ByteArray) -> List<String>
) {
  constructor(
    rootDirectory: File,
    validateCatalog: ValidateStatisticCatalogUseCase,
    validateSvg: ValidateStatisticSvgUseCase
  ) : this(rootDirectory, validateCatalog::invoke, validateSvg::invoke)

  private var verified: VerifiedBundle? = null

  val downloadFile: File
    get() = File(rootDirectory, DOWNLOAD_FILE)

  private val activeDirectoryName: String?
    get() = (currentPointer.takeIf { it.isFile } ?: backupPointer.takeIf { it.isFile })
      ?.readText()?.trim()?.takeIf(DIRECTORY_NAME::matches)

  val currentVersion: Int
    @Synchronized get() = activeDirectoryName?.let { name ->
      val marker = File(File(bundlesDirectory, name), VERSION_FILE)
      if (marker.isFile && marker.length() in 1..10) marker.readText().toIntOrNull() else null
    } ?: 0

  @Synchronized
  fun recordVersion(manifest: StatisticRemoteManifest) {
    val name = activeDirectoryName ?: return
    if (currentSha256 != manifest.bundleSha256 || manifest.bundleVersion <= currentVersion) return
    val directory = File(bundlesDirectory, name)
    val staged = File(directory, "$VERSION_FILE.tmp")
    staged.writeText(manifest.bundleVersion.toString())
    Files.move(staged.toPath(), File(directory, VERSION_FILE).toPath(), ATOMIC_MOVE)
  }

  val currentSha256: String?
    get() = activeDirectoryName?.substringBefore('-')

  fun loadCachedStatistics(): List<StatisticDefinition> = readCurrent().orEmpty()

  @Synchronized
  fun readCurrent(expectedSha256: String? = null): List<StatisticDefinition>? {
    val name = activeDirectoryName ?: return null
    if (expectedSha256 != null && name.substringBefore('-') != expectedSha256) return null
    verified = runCatching {
      val directory = File(bundlesDirectory, name)
      // The same archive digest may be repaired into a new directory. Neither the
      // pointer nor length and mtime alone prove that the installed bytes are intact.
      verified?.takeIf { cached ->
        cached.directory == directory && cached.files.all { (file, revision) ->
          file.isFile && file.length() == revision.size && file.sha256() == revision.sha256
        }
      } ?: loadInstalledBundle(directory)
    }.getOrElseRecoverable { null }
    return verified?.definitions
  }

  @Synchronized
  fun install(
    manifest: StatisticRemoteManifest,
    bundleFile: File
  ): List<StatisticDefinition> {
    validateManifest(manifest)
    check(manifest.bundleVersion >= currentVersion) { "Refusing chart downgrade" }
    check(bundleFile.length() == manifest.bundleSize) {
      "Chart bundle size does not match its manifest"
    }
    check(bundleFile.sha256() == manifest.bundleSha256) {
      "Chart bundle digest does not match its manifest"
    }

    val parsedBundle = parseBundle(bundleFile)
    check(bundlesDirectory.ensureDirectoryExists()) { "Unable to create chart bundle directory" }
    // A damaged current directory may still have icon paths held by an open chart.
    val digest = manifest.bundleSha256
    val canonical = File(bundlesDirectory, digest)
    val target = if (canonical.exists() || activeDirectoryName == digest) {
      File(bundlesDirectory, "$digest-${Uuid.random()}")
    } else {
      canonical
    }
    check(target.mkdir()) { "Unable to create chart bundle directory" }
    try {
      File(target, CATALOG_FILE).writeBytes(parsedBundle.catalog)
      parsedBundle.icons.forEach { (path, bytes) ->
        val iconFile = File(target, path)
        check(iconFile.parentFile?.ensureDirectoryExists() == true) {
          "Unable to create chart icon directory"
        }
        iconFile.writeBytes(bytes)
      }
      val installed = loadInstalledBundle(target)
      File(target, VERSION_FILE).writeText(manifest.bundleVersion.toString())
      publishCurrent(target.name)
      verified = installed
      return installed.definitions
    } catch (failure: Throwable) {
      target.deleteRecursively()
      throw failure
    }
  }

  private fun File.sha256(): String {
    val sink = HashingSink.sha256(blackholeSink())
    source().buffer().use { it.readAll(sink) }
    return sink.hash.hex()
  }

  private fun parseBundle(bundleFile: File): ParsedBundle {
    ZipFileCompat(bundleFile).use { archive ->
      val allEntries = archive.getZipEntries().asSequence().toList()
      check(allEntries.size <= MAX_ZIP_ENTRIES) { "Chart bundle contains too many entries" }
      check(allEntries.none(ZipEntry::isDirectory)) {
        "Chart bundle contains unexpected directory entries"
      }
      val entries = allEntries.filterNot(ZipEntry::isDirectory)
      val names = entries.map(ZipEntry::getName)
      check(names.size == names.toSet().size) { "Chart bundle contains duplicate entries" }

      val catalogEntry = checkNotNull(archive.getEntry(CATALOG_FILE)) {
        "Chart bundle catalog is missing"
      }
      val catalogBytes = archive.getInputStream(catalogEntry).use {
        it.readLimited(MAX_CATALOG_BYTES)
      }
      val bundle = parseAndValidateCatalog(catalogBytes)
      val referencedIcons = bundle.definitions.map { definition ->
        checkNotNull(definition.icon.asset)
      }.toSet()
      check(names.toSet() == referencedIcons + CATALOG_FILE) {
        "Chart bundle contains missing or unreferenced files"
      }

      var totalBytes = catalogBytes.size.toLong()
      val icons = referencedIcons.associateWith { path ->
        val entry = checkNotNull(archive.getEntry(path)) { "Chart icon is missing: $path" }
        val bytes = archive.getInputStream(entry).use {
          it.readLimited(ValidateStatisticSvgUseCase.MAX_SVG_BYTES)
        }
        val errors = checkSvg(bytes)
        check(errors.isEmpty()) { "Invalid chart SVG $path: ${errors.joinToString()}" }
        totalBytes += bytes.size
        check(totalBytes <= MAX_UNCOMPRESSED_BYTES) {
          "Chart bundle expands beyond the allowed size"
        }
        bytes
      }
      return ParsedBundle(catalogBytes, icons)
    }
  }

  private fun loadInstalledBundle(directory: File): VerifiedBundle {
    check(directory.isDirectory) { "Chart bundle directory is missing" }
    val catalogFile = File(directory, CATALOG_FILE)
    check(catalogFile.length() in 1L..MAX_CATALOG_BYTES.toLong()) {
      "Cached chart catalog is invalid"
    }
    val files = mutableMapOf<File, FileRevision>()
    fun File.readVersioned(limit: Int): ByteArray {
      val bytes = inputStream().use { it.readLimited(limit) }
      files[this] = FileRevision(bytes.size.toLong(), bytes.toByteString().sha256().hex())
      return bytes
    }
    val bundle = parseAndValidateCatalog(catalogFile.readVersioned(MAX_CATALOG_BYTES))
    val definitions = bundle.definitions.map { definition ->
      val asset = checkNotNull(definition.icon.asset)
      val iconFile = File(directory, asset)
      if (iconFile !in files) {
        check(iconFile.isFile) { "Cached chart icon is missing: $asset" }
        val iconBytes = iconFile.readVersioned(ValidateStatisticSvgUseCase.MAX_SVG_BYTES)
        check(checkSvg(iconBytes).isEmpty()) { "Cached chart icon is invalid: $asset" }
      }
      definition.copy(icon = definition.icon.copy(localPath = iconFile.absolutePath))
    }
    return VerifiedBundle(directory, files, definitions)
  }

  private fun parseAndValidateCatalog(bytes: ByteArray): StatisticBundle {
    check(bytes.size <= MAX_CATALOG_BYTES) { "Chart catalog is too large" }
    val text = bytes.decodeToString()
    requireBoundedJsonDepth(text)
    val bundle = JsonUtil.json.decodeFromString<StatisticBundle>(text)
    check(bundle.definitions.size <= MAX_STATISTICS) { "Chart catalog has too many rules" }
    check(bundle.definitions.all { it.source == StatisticSource.OFFICIAL }) {
      "Chart bundle contains a non-official rule"
    }
    val errors = checkCatalog(bundle)
    check(errors.isEmpty()) { "Invalid chart catalog: ${errors.joinToString()}" }
    return bundle
  }

  private fun publishCurrent(directoryName: String) {
    val temporaryPointer = File(rootDirectory, "$CURRENT_FILE.tmp")
    temporaryPointer.writeText("$directoryName\n")
    Files.move(temporaryPointer.toPath(), currentPointer.toPath(), ATOMIC_MOVE)
    backupPointer.delete()
  }

  private fun InputStream.readLimited(maximumBytes: Int): ByteArray {
    val output = Buffer()
    source().copyToLimited(output, maximumBytes.toLong()) {
      error("Chart bundle entry is too large")
    }
    return output.readByteArray()
  }

  // This store is a process singleton. Prune before the first icon path is handed out, once.
  private val bundlesDirectory: File by lazy {
    File(rootDirectory, BUNDLES_DIRECTORY).also { bundles ->
      val active = activeDirectoryName
      bundles.listFiles()?.filter { it.name != active }?.forEach { it.deleteRecursively() }
    }
  }

  private val currentPointer: File
    get() = File(rootDirectory, CURRENT_FILE)

  private val backupPointer: File
    get() = File(rootDirectory, "$CURRENT_FILE.bak")

  private data class ParsedBundle(
    val catalog: ByteArray,
    val icons: Map<String, ByteArray>
  )

  private class FileRevision(val size: Long, val sha256: String)

  private class VerifiedBundle(
    val directory: File,
    val files: Map<File, FileRevision>,
    val definitions: List<StatisticDefinition>
  )

  companion object {
    fun validateManifest(manifest: StatisticRemoteManifest) {
      check(manifest.schemaVersion == STATISTIC_SCHEMA_VERSION) {
        "Unsupported chart manifest schema: ${manifest.schemaVersion}"
      }
      check(manifest.bundleVersion >= 1) { "Invalid chart bundle version" }
      check(SHA_256.matches(manifest.bundleSha256)) { "Invalid chart bundle digest" }
      check(manifest.bundleSize in 1..MAX_BUNDLE_BYTES) { "Invalid chart bundle size" }
      check(manifest.minimumAppVersionCode >= 0) { "Invalid minimum app version" }
    }

    const val MAX_BUNDLE_BYTES = 2L * 1024 * 1024
    private const val MAX_CATALOG_BYTES = 256 * 1024
    private const val MAX_UNCOMPRESSED_BYTES = 4L * 1024 * 1024
    private const val MAX_ZIP_ENTRIES = 65
    private const val MAX_STATISTICS = 64
    private const val CATALOG_FILE = "catalog.json"
    private const val BUNDLES_DIRECTORY = "bundles"
    private const val VERSION_FILE = "bundle.version"
    private const val CURRENT_FILE = "current"
    private const val DOWNLOAD_FILE = "chart.bundle.part"
    private val SHA_256 = Regex("[a-f0-9]{64}")
    private val DIRECTORY_NAME = Regex("[a-f0-9]{64}(-[a-f0-9-]{36})?")
  }
}
