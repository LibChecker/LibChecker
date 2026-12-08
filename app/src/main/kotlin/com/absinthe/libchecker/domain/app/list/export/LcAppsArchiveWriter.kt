package com.absinthe.libchecker.domain.app.list.export

import com.absinthe.libchecker.utils.JsonUtil
import com.squareup.moshi.JsonWriter
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import okio.buffer
import okio.sink

internal class LcAppsArchiveWriter(output: OutputStream) : Closeable {
  private val zip = ZipOutputStream(object : BufferedOutputStream(output, 64 * 1024) {
    // The caller closes the underlying stream once, after the ZIP central directory.
    override fun close() = flush()
  }).apply {
    setLevel(Deflater.BEST_SPEED)
  }

  override fun close() = zip.close()

  private val usedPaths = mutableSetOf<String>()
  private val safeZipNameRegex = Regex("[^A-Za-z0-9._-]")

  fun writeIcon(packageName: String, index: Int, bytes: ByteArray): IconEntry {
    val path = buildIconPath(packageName, index)
    zip.putNextEntry(ZipEntry(path))
    zip.write(bytes)
    zip.closeEntry()
    return IconEntry(path, bytes.size.toLong())
  }

  suspend fun writeReports(block: suspend (JsonWriter) -> Unit) {
    zip.putNextEntry(ZipEntry("apps.json"))
    val sink = zip.sink().buffer()
    val writer = JsonWriter.of(sink)
    writer.beginArray()
    block(writer)
    writer.endArray()
    writer.flush()
    zip.closeEntry()
  }

  private fun buildIconPath(packageName: String, index: Int): String {
    val sanitized = packageName.replace(safeZipNameRegex, "_").ifBlank { "app_$index" }
    var path = "icons/$sanitized.png"
    var suffix = 1
    while (!usedPaths.add(path)) {
      path = "icons/$sanitized-$suffix.png"
      suffix++
    }
    return path
  }
}

private val reportAdapter by lazy { JsonUtil.moshi.adapter(ExportReport::class.java) }

internal fun writeReport(writer: JsonWriter, report: ExportReport) {
  reportAdapter.toJson(writer, report)
}
