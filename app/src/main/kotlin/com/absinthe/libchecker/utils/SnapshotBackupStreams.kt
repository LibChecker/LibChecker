package com.absinthe.libchecker.utils

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.BufferedSource
import okio.ByteString.Companion.decodeHex
import okio.buffer
import okio.gzip
import okio.sink
import okio.source

private val GZIP_HEADER = "1f8b".decodeHex()
private const val GZIP_FLAG_FHCRC = 0x02
private const val GZIP_FLAG_FEXTRA = 0x04
private const val GZIP_FLAG_FNAME = 0x08
private const val GZIP_FLAG_FCOMMENT = 0x10
private const val MAX_GZIP_HEADER_BYTES = 128 * 1024

internal fun OutputStream.gzipBackup(): OutputStream = sink().gzip().buffer().outputStream()

internal suspend fun InputStream.stageSnapshotBackup(file: File) {
  val source = source().buffer()
  val compressed = source.rangeEquals(0, GZIP_HEADER)
  if (compressed) validateGzipHeader(source)
  // Leave room for archive staging or database migration. Never trust the gzip size field.
  val limit = if (compressed) file.absoluteFile.parentFile!!.usableSpace / 2 else Long.MAX_VALUE
  val payload = if (compressed) source.gzip() else source
  payload.use { input ->
    file.sink().buffer().use { output ->
      var written = 0L
      while (true) {
        currentCoroutineContext().ensureActive()
        val count = input.read(output.buffer, 64 * 1024L)
        if (count == -1L) break
        written += count
        if (written > limit) throw IOException("Insufficient space to stage snapshot backup")
        output.emitCompleteSegments()
      }
    }
  }
}

private fun validateGzipHeader(source: BufferedSource) {
  val header = source.peek()
  var remaining = MAX_GZIP_HEADER_BYTES
  fun readByte(): Int {
    if (remaining == 0) throw IOException("Gzip header too large")
    remaining--
    return header.readByte().toInt() and 0xff
  }

  var flags = 0
  repeat(10) { index ->
    val byte = readByte()
    if (index == 3) flags = byte
  }
  if (flags and GZIP_FLAG_FEXTRA != 0) {
    repeat(readByte() or (readByte() shl 8)) { readByte() }
  }
  if (flags and GZIP_FLAG_FNAME != 0) readZeroTerminated(::readByte)
  if (flags and GZIP_FLAG_FCOMMENT != 0) readZeroTerminated(::readByte)
  if (flags and GZIP_FLAG_FHCRC != 0) repeat(2) { readByte() }
}

private fun readZeroTerminated(readByte: () -> Int) {
  while (true) {
    if (readByte() == 0) return
  }
}
