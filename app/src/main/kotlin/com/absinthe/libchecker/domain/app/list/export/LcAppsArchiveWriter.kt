package com.absinthe.libchecker.domain.app.list.export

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

  private val iconPaths = LcApps.IconPaths()

  fun writeIcon(packageName: String, index: Int, bytes: ByteArray): IconEntry {
    val path = iconPaths.next(packageName, index)
    zip.putNextEntry(ZipEntry(path))
    zip.write(bytes)
    zip.closeEntry()
    return IconEntry(path, bytes.size.toLong())
  }

  suspend fun writeReports(block: suspend ((ExportReport) -> Unit) -> Unit) {
    zip.putNextEntry(ZipEntry(LcApps.REPORT_PATH))
    val sink = zip.sink().buffer()
    LcApps.writeReports(sink, block)
    // Drain the final segment without closing the ZIP or flushing the provider.
    sink.emit()
    zip.closeEntry()
  }
}
