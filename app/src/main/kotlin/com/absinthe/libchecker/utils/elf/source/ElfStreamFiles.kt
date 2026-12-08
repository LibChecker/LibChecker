@file:JvmName("ElfStreamFiles")

package com.absinthe.libchecker.utils.elf.source

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer

@Throws(IOException::class)
internal fun readInitialBuffer(input: InputStream, size: Int, checkCancellation: Runnable): ByteBuffer = runCatching {
  checkCancellation.run()
  val buffer = ByteBuffer.allocate(size)
  while (buffer.hasRemaining()) {
    val count = input.read(buffer.array(), buffer.position(), buffer.remaining())
    if (count == -1) break
    checkCancellation.run()
    if (count == 0) {
      val value = input.read()
      if (value == -1) break
      buffer.put(value.toByte())
    } else {
      buffer.position(buffer.position() + count)
    }
  }
  buffer
}.getOrElse { error ->
  input.closeAfter(error)
  throw error
}

@Throws(IOException::class)
internal fun spill(file: File, buffer: ByteBuffer, length: Int, checkCancellation: Runnable): RandomAccessFile {
  var opened: RandomAccessFile? = null
  return runCatching {
    val output = RandomAccessFile(file, "rw")
    opened = output
    // Unlink immediately where supported. The open descriptor remains usable.
    file.delete()
    val initial = ByteBuffer.wrap(buffer.array(), 0, length)
    while (initial.hasRemaining()) {
      checkCancellation.run()
      output.channel.write(initial)
    }
    output
  }.getOrElse { error ->
    opened?.closeAfter(error)
    file.delete()
    throw error
  }
}

private fun Closeable.closeAfter(previous: Throwable?): Throwable? {
  val failure = runCatching { close() }.exceptionOrNull() ?: return previous
  if (failure !is IOException) throw failure
  if (previous == null) return failure
  previous.addSuppressed(failure)
  return previous
}

@Throws(IOException::class)
internal fun closeFiles(input: InputStream, overflow: RandomAccessFile?, file: File?) {
  val first = input.closeAfter(null)
  val failure = overflow?.closeAfter(first) ?: first
  file?.delete()
  if (failure != null) throw failure
}
