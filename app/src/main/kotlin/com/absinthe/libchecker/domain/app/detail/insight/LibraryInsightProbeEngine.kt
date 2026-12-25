package com.absinthe.libchecker.domain.app.detail.insight

import android.content.pm.PackageInfo
import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.domain.app.buildmetadata.evidenceSplits
import com.absinthe.libchecker.domain.app.buildmetadata.visitEvidenceArchives
import com.absinthe.libchecker.utils.apk.ArtifactRevision
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.toByteString

class LibraryInsightProbeEngine(private val openArchive: (File) -> IZipFile = ::ZipFileCompat) {

  // ponytail: retain only the latest probe; use a bounded cache if cross-library reuse is needed.
  @Volatile
  private var cachedProbe: Pair<ProbeCacheKey, LibraryInsightProbeResult>? = null

  suspend fun probe(
    packageInfo: PackageInfo,
    definition: LibraryInsightDefinition,
    installed: Boolean = true
  ): LibraryInsightProbeResult = withContext(Dispatchers.IO) {
    val archives = listOfNotNull(packageInfo.applicationInfo?.sourceDir?.let(::File)) + packageInfo.evidenceSplits(installed, preserveOrder = true)
    val nativeDir = packageInfo.applicationInfo?.nativeLibraryDir?.takeIf { installed }
    val files = archives + definition.probes.mapNotNull { probe ->
      probe.source.fileName?.let { name -> nativeDir?.let { File(it, name) } }
    }
    val cacheKey = ProbeCacheKey(packageInfo.packageName, definition.probes, ArtifactRevision.capture(packageInfo.lastUpdateTime, files))
    cachedProbe?.takeIf { it.first == cacheKey }?.let { return@withContext it.second }
    val batch = ProbeBatch(packageInfo, archives, nativeDir, coroutineContext)
    val result = batch.scan(definition.probes)
    if (!batch.readFailed && result.values.values.any { it.isNotEmpty() } && cacheKey.revision.isCurrent(requireReadable = false)) {
      cachedProbe = cacheKey to result
    }
    result
  }

  private inner class ProbeBatch(
    private val packageInfo: PackageInfo,
    private val archives: List<File>,
    private val nativeDir: String?,
    private val probeContext: CoroutineContext
  ) {
    private val values = linkedMapOf<String, LinkedHashSet<String>>()
    private var evidenceFound = false
    var readFailed = false
      private set

    private val pending = mutableListOf<(IZipFile) -> Boolean>()
    private val pendingOutputs = mutableSetOf<String>()

    fun scan(probes: List<LibraryInsightDefinition.Probe>): LibraryInsightProbeResult {
      val (headers, files) = probes.partition { it.source.operator == LibraryInsightDefinitionValidator.SOURCE_ARCHIVE_ENTRY }
      headers.forEach(::addHeaderProbe)
      files.forEach(::addFileProbe)
      scanPending()
      probeContext.ensureActive()
      return LibraryInsightProbeResult(evidenceFound, values.mapValues { it.value.toList() })
    }

    private fun scanPending() {
      if (pending.isEmpty()) return
      packageInfo.visitEvidenceArchives(archives, probeContext::ensureActive, { readFailed = true }, pending::isNotEmpty, openArchive) { zip ->
        pending.removeAll { scan ->
          probeContext.ensureActive()
          runCatching { scan(zip) }.getOrElseRecoverable {
            readFailed = true
            false
          }
        }
      }
      pending.clear()
      pendingOutputs.clear()
    }

    private fun addHeaderProbe(probe: LibraryInsightDefinition.Probe) {
      var remaining = probe.reader.maxTotalBytes
      probe.captures.mapTo(pendingOutputs) { it.output }
      pending += { zip ->
        fun complete() = remaining <= 0 || probe.captures.all { values[it.output].orEmpty().size >= it.maxResults }
        for (path in probe.source.archivePaths) {
          if (complete()) break
          val entry = zip.getEntry(path) ?: continue
          val limit = minOf(remaining, probe.reader.maxBytesPerFile)
          zip.getInputStream(entry).use { stream ->
            val input = ProbeInputStream(stream, limit, probeContext)
            try {
              val prefix = readEntryPrefix(input, entry.size, probe.source.container) {
                ProbeInputStream(zip.getInputStream(entry), Long.MAX_VALUE, probeContext)
              } ?: return@use
              for (capture in probe.captures) {
                val output = values.getOrPut(capture.output, ::linkedSetOf)
                if (output.size < capture.maxResults) {
                  BinaryHeaderReader.read(prefix.bytes, prefix.size, probe.reader.layouts, capture.formats)?.let {
                    output.add(it)
                    evidenceFound = true
                  }
                }
              }
            } catch (error: java.io.IOException) {
              readFailed = true
            } finally {
              remaining -= input.consumed
            }
          }
        }
        complete()
      }
    }

    private fun addFileProbe(probe: LibraryInsightDefinition.Probe) {
      probeContext.ensureActive()
      // Captures sharing an output compete for its result limit. Preserve probe
      // priority across all splits before letting the next probe write that output.
      if (probe.captures.any { it.output in pendingOutputs }) scanPending()
      val captures = probe.captures.associateWith { values.getOrPut(it.output, ::linkedSetOf) }
      var remainingTotal = probe.reader.maxTotalBytes

      fun scan(input: InputStream) {
        if (remainingTotal <= 0 || captures.all { (capture, output) -> output.size >= capture.maxResults }) return
        val limit = minOf(probe.reader.maxBytesPerFile, remainingTotal)
        val consumed = when (probe.reader.operator) {
          LibraryInsightDefinitionValidator.READER_ASCII_STRINGS -> {
            scanAsciiStrings(input, limit, probeContext) { token ->
              captures.forEach { (capture, output) ->
                if (output.size < capture.maxResults) {
                  capture.findValue(token)?.let(output::add)
                }
              }
            }
          }

          LibraryInsightDefinitionValidator.READER_FILE_SHA256 -> {
            scanSha256(input, limit, probeContext) { digest ->
              captures.forEach { (capture, output) ->
                if (output.size < capture.maxResults) {
                  capture.findValue(digest)?.let(output::add)
                }
              }
            }
          }

          else -> 0L
        }
        remainingTotal = (remainingTotal - consumed).coerceAtLeast(0)
      }

      val directFile = probe.source.fileName?.let { name -> nativeDir?.let { File(it, name) } }
        ?.takeIf { it.isFile && it.canRead() }
      var directSourceScanned = false
      if (directFile != null) {
        evidenceFound = true
        runCatching {
          directFile.inputStream().buffered().use(::scan)
          directSourceScanned = true
        }.getOrElseRecoverable { exception ->
          readFailed = true
          // Fall back to the packaged copy below.
        }
      }

      fun complete() = remainingTotal <= 0 || captures.all { (capture, output) -> output.size >= capture.maxResults }
      if (!directSourceScanned && !complete()) {
        probe.captures.mapTo(pendingOutputs) { it.output }
        pending += { zip ->
          for (path in probe.source.archivePaths) {
            if (complete()) break
            val entry = zip.getEntry(path) ?: continue
            evidenceFound = true
            zip.getInputStream(entry).buffered().use(::scan)
          }
          complete()
        }
      }
    }
  }

  private fun readEntryPrefix(
    input: InputStream,
    size: Long,
    container: LibraryInsightDefinition.Container?,
    reopen: () -> InputStream = { error("Archive cannot be reopened") }
  ): ArchiveEntryPrefix? {
    if (container != null) {
      return when (container.format) {
        "unityfs" -> UnityFsArchive.readEntryPrefix(input, size, container.entry, HEADER_PREFIX_BYTES, reopen)
        else -> null
      }
    }
    if (size <= 0) return null
    val bytes = ByteArray(minOf(size, HEADER_PREFIX_BYTES.toLong()).toInt())
    var used = 0
    while (used < bytes.size) {
      val count = input.read(bytes, used, bytes.size - used)
      if (count < 0) break
      used += count
    }
    return ArchiveEntryPrefix(if (used == bytes.size) bytes else bytes.copyOf(used), size)
  }

  private data class ProbeCacheKey(val packageName: String?, val probes: List<LibraryInsightDefinition.Probe>, val revision: ArtifactRevision)

  private fun scanAsciiStrings(
    input: InputStream,
    limit: Long,
    coroutineContext: CoroutineContext,
    onToken: (String) -> Unit
  ): Long {
    val buffer = ByteArray(BUFFER_SIZE)
    val token = StringBuilder()
    var discardToken = false
    var consumed = 0L

    fun flushToken() {
      if (!discardToken && token.length >= MIN_TOKEN_LENGTH) onToken(token.toString())
      token.setLength(0)
      discardToken = false
    }

    while (consumed < limit) {
      coroutineContext.ensureActive()
      val count = input.read(buffer, 0, minOf(buffer.size.toLong(), limit - consumed).toInt())
      if (count < 0) {
        flushToken()
        return consumed
      }
      consumed += count
      for (index in 0 until count) {
        val value = buffer[index].toInt() and 0xff
        if (value in PRINTABLE_ASCII_RANGE) {
          if (!discardToken) {
            if (token.length < LibraryInsightDefinitionValidator.MAX_TOKEN_LENGTH) {
              token.append(value.toChar())
            } else {
              token.setLength(0)
              discardToken = true
            }
          }
        } else {
          flushToken()
        }
      }
    }
    if (token.isNotEmpty()) {
      coroutineContext.ensureActive()
      val nextValue = input.read()
      if (nextValue < 0 || nextValue !in PRINTABLE_ASCII_RANGE) {
        flushToken()
      }
      if (nextValue >= 0) consumed++
    }
    return consumed
  }

  private fun scanSha256(
    input: InputStream,
    limit: Long,
    coroutineContext: CoroutineContext,
    onDigest: (String) -> Unit
  ): Long {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(BUFFER_SIZE)
    var consumed = 0L
    while (true) {
      coroutineContext.ensureActive()
      val remaining = limit - consumed
      if (remaining <= 0) {
        if (input.read() >= 0) return consumed + 1
        break
      }
      val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
      if (count < 0) break
      consumed += count
      digest.update(buffer, 0, count)
    }
    onDigest(digest.digest().toByteString().hex())
    return consumed
  }

  private fun LibraryInsightDefinition.Capture.findValue(token: String): String? {
    return when (type) {
      LibraryInsightDefinitionValidator.CAPTURE_SHA1 -> SHA1.find(token)?.value?.lowercase()

      LibraryInsightDefinitionValidator.CAPTURE_SEMVER_CHANNEL -> SEMVER_CHANNEL.find(token)?.groupValues?.get(1)

      LibraryInsightDefinitionValidator.CAPTURE_SEMVER -> SEMVER.find(token)?.groupValues?.get(1)

      LibraryInsightDefinitionValidator.CAPTURE_PREFIXED_SEMVER -> {
        val prefix = prefix ?: return null
        val start = token.indexOf(prefix).takeIf { it >= 0 }?.plus(prefix.length) ?: return null
        PREFIXED_SEMVER.matchAt(token, start)?.groupValues?.get(1)
      }

      LibraryInsightDefinitionValidator.CAPTURE_SHA256 -> SHA256.find(token)?.value?.lowercase()

      else -> null
    }
  }

  private companion object {
    const val HEADER_PREFIX_BYTES = 512
    const val BUFFER_SIZE = 32 * 1024
    const val MIN_TOKEN_LENGTH = 4
    const val SEMVER_VALUE_PATTERN =
      "[0-9]+\\.[0-9]+\\.[0-9]+(?:-[0-9A-Za-z][0-9A-Za-z.-]*)?(?:\\+[0-9A-Za-z][0-9A-Za-z.-]*)?"
    val PRINTABLE_ASCII_RANGE = 0x20..0x7e
    val SHA1 = Regex("(?i)(?<![0-9a-f])[0-9a-f]{40}(?![0-9a-f])")
    val SHA256 = Regex("(?i)(?<![0-9a-f])[0-9a-f]{64}(?![0-9a-f])")
    val SEMVER = Regex("(?<![0-9A-Za-z])($SEMVER_VALUE_PATTERN)(?![0-9A-Za-z])")
    val PREFIXED_SEMVER = Regex("($SEMVER_VALUE_PATTERN)(?![0-9A-Za-z])")
    val SEMVER_CHANNEL = Regex("(?<![0-9A-Za-z])([0-9]+\\.[0-9]+\\.[0-9]+(?:-[0-9A-Za-z.-]+)?)\\s+\\((?:stable|beta|dev|main)\\)")
  }
}

// InputStream.skip uses read on this wrapper, so traversing deflated outer entries costs budget too.
private class ProbeInputStream(
  private val upstream: InputStream,
  private val limit: Long,
  private val context: CoroutineContext
) : InputStream() {
  var consumed = 0L
    private set

  override fun read(): Int {
    context.ensureActive()
    if (consumed >= limit) return -1
    return upstream.read().also { if (it >= 0) consumed++ }
  }

  override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
    context.ensureActive()
    if (length == 0) return 0
    if (consumed >= limit) return -1
    return upstream.read(buffer, offset, minOf(length.toLong(), limit - consumed).toInt())
      .also { if (it > 0) consumed += it }
  }

  override fun skip(count: Long): Long {
    context.ensureActive()
    if (consumed >= limit) return 0
    return upstream.skip(minOf(count, limit - consumed)).also { if (it > 0) consumed += it }
  }
}
