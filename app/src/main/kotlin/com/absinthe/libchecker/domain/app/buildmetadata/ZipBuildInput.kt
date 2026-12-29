package com.absinthe.libchecker.domain.app.buildmetadata

import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.utils.dex.DexArchiveScanner
import com.absinthe.libchecker.utils.dex.StoredDexQuery
import com.absinthe.libchecker.utils.dex.StreamingDexClassScanner
import com.absinthe.libchecker.utils.dex.visitBufferedDexFiles
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import io.github.libchecker.kapk.DexStringView
import io.github.libchecker.kapk.DexView
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.util.Properties
import java.util.zip.ZipEntry

/** Borrow the caller's ZIP and preserve entry identity, including duplicate names. */
internal class ZipBuildInput(private val zip: IZipFile) : ApkBuildInput<ZipEntry> {
  override fun entries() = zip.getZipEntries().asSequence()
  override fun find(name: String) = zip.getEntry(name)
  override fun name(entry: ZipEntry): String = entry.name
  override fun isDirectory(entry: ZipEntry) = entry.isDirectory

  override fun readText(entry: ZipEntry, maxChars: Int, checkCancelled: () -> Unit): String = InputStreamReader(zip.getInputStream(entry), Charsets.UTF_8).use { reader ->
    val buffer = CharArray(DEFAULT_BUFFER_SIZE)
    buildString {
      while (true) {
        checkCancelled()
        val count = reader.read(buffer)
        if (count < 0) break
        require(count <= maxChars - length) { "Oversized metadata" }
        append(buffer, 0, count)
      }
    }
  }

  override fun firstLine(entry: ZipEntry, maxChars: Int, checkCancelled: () -> Unit): String = zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { reader ->
    buildString {
      while (true) {
        if (length % 256 == 0) checkCancelled()
        val next = reader.read()
        if (next == -1 || next == 10 || next == 13) break
        require(length < maxChars) { "Oversized component version" }
        append(next.toChar())
      }
    }
  }

  override fun property(entry: ZipEntry, key: String, checkCancelled: () -> Unit): String? = zip.getInputStream(entry).cancellable(checkCancelled).use { input ->
    Properties().apply { load(input) }.getProperty(key)
  }

  override fun firstValue(entry: ZipEntry, prefix: String, checkCancelled: () -> Unit): String? = zip.getInputStream(entry).cancellable(checkCancelled).bufferedReader().useLines { lines ->
    lines.firstNotNullOfOrNull { line ->
      checkCancelled()
      if (line.startsWith(prefix)) line.removePrefix(prefix).takeIf { it.isNotBlank() } else null
    }
  }

  override fun versionHeader(entry: ZipEntry, validCounts: IntRange): List<Int>? = DataInputStream(BufferedInputStream(zip.getInputStream(entry))).use { input ->
    val count = input.readInt()
    if (count in validCounts) List(count) { input.readInt() } else null
  }

  override fun scanClasses(
    entries: List<ZipEntry>?,
    patterns: List<String>,
    hasAny: Boolean,
    probeRuntime: Boolean,
    checkCancelled: () -> Unit,
    onFailure: (UsageFailure) -> Unit
  ): ClassEvidence {
    val probe = if (probeRuntime) KotlinUsageDetector.runtimeProbe(entries) else null
    val classes = DexArchiveScanner.scanDexClasses(zip, patterns, hasAny, checkCancelled, { onFailure(it.failureKind()) }, entries, probe)
    return ClassEvidence(classes, probe?.takeIf { it.complete }?.matches)
  }

  override fun scanRuntime(entries: List<ZipEntry>?, checkCancelled: () -> Unit, onFailure: (UsageFailure) -> Unit): Boolean = KotlinUsageDetector.scanRuntime(zip, checkCancelled, entries) { onFailure(it.failureKind()) }

  private fun Exception.failureKind() = if (this is StreamingDexClassScanner.ScanLimitExceeded) UsageFailure.BUDGET else UsageFailure.READ

  override fun visitDex(
    fullIfPresent: String?,
    visitStrings: (suspend (DexStringView) -> Unit)?,
    checkCancelled: () -> Unit,
    onReadFailure: () -> Unit,
    visit: suspend (DexView) -> Unit
  ): Boolean {
    var complete = true
    runCatching {
      zip.visitBufferedDexFiles(
        checkCancelled = checkCancelled,
        exhaustive = true,
        skipMissing = true,
        stringQuery = if (fullIfPresent == null && visitStrings == null) null else StoredDexQuery(fullIfPresent, visitStrings),
        onFailure = { _, _ ->
          complete = false
          onReadFailure()
        }
      ) { dex, _, _ -> visit(dex) }
    }.getOrElseRecoverable {
      complete = false
      onReadFailure()
    }
    return complete
  }
}

private fun InputStream.cancellable(checkCancelled: () -> Unit): InputStream = object : FilterInputStream(this) {
  override fun read(): Int {
    checkCancelled()
    return super.read()
  }

  override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
    checkCancelled()
    return `in`.read(buffer, offset, minOf(length, DEFAULT_BUFFER_SIZE))
  }
}
