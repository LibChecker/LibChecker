package com.absinthe.libchecker.utils.apk

import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer.STRING_ABI_MAP
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.Charset
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import java.util.zip.ZipEntry
import kotlinx.coroutines.CancellationException

internal data class PreviewArchive(
  val manifest: ByteArray,
  val nativeLibs: Map<Int, List<Pair<String, Int>>>
)

internal class InvalidPreviewDirectory(cause: Exception) : Exception(cause)

internal class PreviewZipReader(private val checkCancelled: () -> Unit) {
  fun read(
    archiveLength: Long,
    tail: ByteArray,
    readRange: (Long, Long) -> ByteArray
  ): PreviewArchive {
    val directory = try {
      val i = tail.endRecord() ?: error("EOCD signature not found")
      val classic = tail.directoryAt(i)
      if (classic.totalEntries == 0xffff || classic.offset == ZIP32_MAX || classic.size == ZIP32_MAX) {
        val offset = tail.zip64Offset(i - ZIP64_LOCATOR)
        val relative = offset - (archiveLength - tail.size)
        val record = if (relative >= 0 && relative <= tail.size - ZIP64_END) {
          tail.copyOfRange(relative.toInt(), relative.toInt() + ZIP64_END)
        } else {
          readRange(offset, ZIP64_END.toLong())
        }
        record.zip64Directory(preview = true)
      } else {
        classic
      }
    } catch (error: Exception) {
      if (error is CancellationException) throw error
      throw InvalidPreviewDirectory(error)
    }
    require(directory.size in 0..MAX_RANGE_BYTES.toLong()) { "Central directory exceeds preview budget" }
    require(directory.totalEntries in 0..MAX_DIRECTORY_ENTRIES) { "Too many ZIP entries for preview" }
    require(directory.offset in 0..archiveLength && directory.size <= archiveLength - directory.offset) { "Invalid central directory bounds" }

    // Count every record, but retain only the first manifest and the displayed libraries.
    val bytes = readRange(directory.offset, directory.size)
    val libs = mutableMapOf<Int, MutableList<Pair<String, Int>>>()
    var manifest: ZipLocation? = null
    var count = 0
    directory.walk(bytes, resync = true, checkCancelled = checkCancelled) { record, start, end, extraEnd ->
      require(++count <= MAX_DIRECTORY_ENTRIES) { "Too many ZIP entries for preview" }
      val length = end - start
      if (length == MANIFEST_ENTRY_NAME.length && bytes.matchesAscii(start, MANIFEST_ENTRY_NAME)) {
        if (manifest == null) manifest = ZipLocation(bytes, record, end, extraEnd)
      } else if (length >= 8 && bytes.matchesAscii(start, "lib/") && bytes.matchesAscii(end - 3, ".so")) {
        val utf8 = bytes.readUInt16Le(record + ZipEntry.CENFLG) and 0x800 != 0
        val name = String(bytes, start, length, if (utf8) Charsets.UTF_8 else legacyCharset)
        val slash = name.indexOf('/', 4)
        if (slash < 0 || name.indexOf('/', slash + 1) >= 0) return@walk
        val abi = STRING_ABI_MAP[name.substring(4, slash)] ?: return@walk
        val size = ZipLocation(bytes, record, end, extraEnd).size
        libs.getOrPut(abi) { mutableListOf() }.add(name.substring(slash + 1) to size.toInt())
      }
    }
    val entry = manifest ?: error("Target entry $MANIFEST_ENTRY_NAME not found")
    require(entry.compressed in 0..MAX_MANIFEST_BYTES.toLong() && entry.size in 0..MAX_MANIFEST_BYTES.toLong()) { "Manifest exceeds preview budget" }
    require(entry.hasOffset && entry.offset in 0..archiveLength - ZipEntry.LOCHDR) { "Invalid local header offset" }
    val header = readRange(entry.offset, ZipEntry.LOCHDR.toLong())
    require(header.readUInt32Le(0) == ZipEntry.LOCSIG) { "Invalid local header signature" }
    val start = header.localDataOffset(entry.offset)
    require(start in 0..archiveLength - entry.compressed) { "Invalid manifest range" }
    val data = readRange(start, entry.compressed)
    return PreviewArchive(decompressEntry(data, header.readUInt16Le(ZipEntry.LOCHOW)), libs)
  }

  private fun decompressEntry(compressedData: ByteArray, method: Int): ByteArray = when (method) {
    0 -> compressedData.also { require(it.size <= MAX_MANIFEST_BYTES) { "Manifest exceeds preview budget" } }

    8 -> if (compressedData.isEmpty()) {
      ByteArray(0)
    } else {
      val inflater = Inflater(true)
      try {
        InflaterInputStream(compressedData.inputStream(), inflater).use {
          readPreviewBytes(it, MAX_MANIFEST_BYTES, checkCancelled)
        }
      } finally {
        inflater.end()
      }
    }

    else -> error("Unsupported compression method: $method")
  }

  companion object {
    private const val MANIFEST_ENTRY_NAME = "AndroidManifest.xml"
    private val legacyCharset by lazy { if (Charset.isSupported("Cp437")) Charset.forName("Cp437") else Charsets.UTF_8 }
    const val EOCD_PROBE_BYTES = ZIP_TAIL.toLong() + ZIP64_LOCATOR + ZIP64_END
    const val MAX_RANGE_BYTES = 32 * 1024 * 1024
    private const val MAX_MANIFEST_BYTES = 16 * 1024 * 1024
    private const val MAX_DIRECTORY_ENTRIES = 250_000
  }
}

internal fun readPreviewBytes(input: InputStream, budget: Int, checkCancelled: () -> Unit): ByteArray {
  val output = ByteArrayOutputStream(minOf(DEFAULT_BUFFER_SIZE, budget))
  val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
  while (true) {
    checkCancelled()
    val count = input.read(buffer, 0, minOf(buffer.size, budget - output.size() + 1))
    if (count < 0) break
    require(count <= budget - output.size()) { "Response exceeds preview budget" }
    output.write(buffer, 0, count)
  }
  return output.toByteArray()
}
