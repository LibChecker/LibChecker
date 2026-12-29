package com.absinthe.libchecker.utils.apk

import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.utils.copyToLimited
import io.github.libchecker.kapk.Apk
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import kotlin.time.Clock
import kotlin.uuid.Uuid
import okio.ByteString.Companion.encodeUtf8
import okio.sink
import okio.source
import timber.log.Timber

internal object ApkArchiveStager {

  private const val MAX_APK_ENTRIES = 256
  private const val MAX_ENTRY_BYTES = 4L * 1024 * 1024 * 1024
  private const val MAX_TOTAL_BYTES = 8L * 1024 * 1024 * 1024
  private const val MAX_CACHE_BYTES = 12L * 1024 * 1024 * 1024
  private const val CACHE_MAX_AGE_MILLIS = 7L * 24 * 60 * 60 * 1000

  // The fallback charges directory reads and XAPK metadata in addition to the staged members.
  private val importOptions = Apk.defaultOptions.copy(
    inputBytes = MAX_TOTAL_BYTES + Apk.defaultOptions.inputBytes,
    outputBytes = MAX_TOTAL_BYTES + Apk.defaultOptions.outputBytes
  )

  fun open(file: File): ZipFileCompat = ZipFileCompat(file, importOptions)

  @Synchronized
  fun stage(
    archive: File,
    cacheRoot: File,
    zipFile: ZipFileCompat,
    entries: List<Pair<ZipEntry, String>>,
    requiredBase: String? = null
  ): List<File> {
    require(entries.isNotEmpty()) { "Archive contains no APK entries" }
    require(entries.size <= MAX_APK_ENTRIES) { "Archive contains too many APK entries" }

    val normalized = entries.map { (entry, outputName) ->
      require(!entry.isDirectory) { "APK entry is a directory: ${entry.name}" }
      val safeName = outputName.substringAfterLast('/').substringAfterLast('\\')
      require(safeName.isNotBlank() && safeName.endsWith(".apk", ignoreCase = true)) {
        "Invalid APK output name"
      }
      entry to safeName
    }
    val uniqueNames = HashSet<String>(normalized.size)
    require(normalized.all { uniqueNames.add(it.second) }) {
      "Archive contains duplicate APK filenames"
    }
    // Parsers can probe the same container in sequence. Reject a non-match before
    // pruning the cache or writing any member, using the actual staged filenames.
    require(requiredBase == null || requiredBase in uniqueNames) { "Missing base APK" }
    require(normalized.all { (entry, _) -> entry.size in -1..MAX_ENTRY_BYTES }) {
      "Archive contains an oversized APK entry"
    }
    val declaredTotal = normalized.sumOf { (entry, _) -> entry.size.coerceAtLeast(0L) }
    require(declaredTotal <= MAX_TOTAL_BYTES) { "Expanded APK archive is too large" }

    val key = archive.cacheKey()
    check(cacheRoot.mkdirs() || cacheRoot.isDirectory) { "Unable to create APK cache directory" }
    pruneCache(cacheRoot, key)
    val targetDir = File(cacheRoot, key)
    ApkArchiveCache.trackStagedDirectory(archive, targetDir, uniqueNames)
    if (targetDir.isDirectory) {
      val cached = normalized.map { File(targetDir, it.second) }
      if (cached.all { it.isFile }) return cached
    }

    val stagingDir = File(cacheRoot, ".$key-${Uuid.random()}.tmp")
    stagingDir.deleteRecursively()
    check(stagingDir.mkdirs()) { "Unable to create APK staging directory" }
    try {
      check(stagingDir.usableSpace >= declaredTotal) { "Insufficient space to stage APK archive" }
      var totalBytes = 0L
      val staged = normalized.map { (entry, safeName) ->
        val output = File(stagingDir, safeName)
        zipFile.getInputStream(entry).use { input ->
          output.sink().use { sink ->
            val limit = minOf(MAX_ENTRY_BYTES, MAX_TOTAL_BYTES - totalBytes)
            totalBytes += input.source().copyToLimited(sink, limit) {
              error(if (limit == MAX_ENTRY_BYTES) "Expanded APK entry is too large" else "Expanded APK archive is too large")
            }
          }
        }
        check(entry.size < 0 || output.length() == entry.size) {
          "Expanded APK entry size does not match its ZIP metadata"
        }
        output
      }
      if (targetDir.isDirectory && ApkArchiveCache.isStagedDirectoryActive(targetDir)) {
        // An evicted split can be restored while another reader still uses the surviving files.
        return staged.map { source ->
          val destination = File(targetDir, source.name)
          check(destination.isFile || source.renameTo(destination)) { "Unable to restore APK entry" }
          destination
        }
      }
      targetDir.deleteRecursively()
      check(stagingDir.renameTo(targetDir)) { "Unable to publish APK staging directory" }
      return staged.map { File(targetDir, it.name) }
    } finally {
      stagingDir.deleteRecursively()
    }
  }

  // Imported archives have unique paths, so their extracted APKs cannot be reused after release.
  @Synchronized
  fun discardInactive(directory: File, names: Set<String>) {
    if (ApkArchiveCache.isStagedDirectoryActive(directory)) return
    try {
      if (Files.isSymbolicLink(directory.toPath())) return
      names.forEach { File(directory, it).delete() }
      directory.delete()
    } catch (e: SecurityException) {
      Timber.w(e, "Unable to delete staged APK files")
    }
  }

  private fun pruneCache(cacheRoot: File, activeKey: String) {
    val now = Clock.System.now().toEpochMilliseconds()
    val directories = cacheRoot.listFiles().orEmpty()
      .filter { it.isDirectory && it.name != activeKey && !ApkArchiveCache.isStagedDirectoryActive(it) }
      .sortedByDescending { it.lastModified() }
    var retainedBytes = 0L
    directories.forEach { directory ->
      val size = directory.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
      val expired = now - directory.lastModified() > CACHE_MAX_AGE_MILLIS
      if (expired || retainedBytes + size > MAX_CACHE_BYTES || directory.name.startsWith('.')) {
        directory.deleteRecursively()
      } else {
        retainedBytes += size
      }
    }
  }

  private fun File.cacheKey(): String {
    val identity = "$canonicalPath\u0000${length()}\u0000${lastModified()}"
    return identity.encodeUtf8().sha256().substring(0, 16).hex()
  }
}
