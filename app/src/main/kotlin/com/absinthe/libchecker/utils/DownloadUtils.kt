package com.absinthe.libchecker.utils

import com.absinthe.libchecker.api.SourceRace
import com.absinthe.libchecker.api.cancellable
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import okio.ForwardingSource
import okio.HashingSink
import okio.blackholeSink
import okio.buffer
import okio.sink
import okio.source

// Only remote reads and content mismatches warrant trying another source.
private class TransferFailure(message: String, cause: IOException? = null) : IOException(message, cause)

private class Transfer(val url: String, val call: Call, val response: Response)

/** Race through the first byte only. A stalled or corrupt winner releases the file for a fresh attempt. */
internal suspend fun SourceRace.download(
  client: OkHttpClient,
  urls: List<String>,
  destination: File,
  size: Long,
  sha256: String
) = withContext(Dispatchers.IO) {
  require(size >= 0)
  if (destination.isFile && destination.length() == size) {
    val hash = HashingSink.sha256(blackholeSink())
    destination.source().buffer().use { it.readAll(hash) }
    if (hash.hash.hex() == sha256) return@withContext
  }
  val directory = requireNotNull(destination.parentFile)
  directory.mkdirs()
  val temporary = File.createTempFile("download-", ".part", directory)
  val failed = ConcurrentHashMap.newKeySet<String>()
  val transport = client.newBuilder().cache(null).build()
  try {
    while (true) {
      val opened = ConcurrentLinkedQueue<Transfer>()
      try {
        val winner = fetch(urls.filterNot(failed::contains)) { url ->
          val call = transport.newCall(Request.Builder().url(url).build())
          try {
            call.cancellable {
              val response = call.execute()
              val transfer = Transfer(url, call, response)
              opened.add(transfer)
              val body = response.body
              if (!response.isSuccessful || body.contentLength() > size || (size > 0 && !body.source().request(1))) {
                throw IOException("Invalid download response: HTTP ${response.code}")
              }
              transfer
            }
          } catch (failure: IOException) {
            call.cancel()
            currentCoroutineContext().ensureActive()
            failed.add(url)
            throw failure
          }
        }
        opened.filterNot { it === winner }.forEach { it.call.cancel() }
        try {
          val hasFallback = urls.any { it != winner.url && it !in failed }
          winner.save(temporary, size, sha256, if (hasFallback) stallTimeout(winner.url) else 8_000)
        } catch (failure: TransferFailure) {
          currentCoroutineContext().ensureActive()
          failed.add(winner.url)
          if (urls.all(failed::contains)) throw failure
          continue
        }
        ensureActive()
        Files.move(temporary.toPath(), destination.toPath(), ATOMIC_MOVE)
        break
      } finally {
        opened.forEach { it.response.close() }
      }
    }
  } finally {
    temporary.delete()
  }
}

private suspend fun Transfer.save(file: File, size: Long, sha256: String, idleMillis: Long) = coroutineScope {
  val progress = AtomicLong(System.nanoTime())
  val watchdog = launch(Dispatchers.IO) {
    while (true) {
      val remaining = idleMillis - (System.nanoTime() - progress.get()) / 1_000_000
      if (remaining <= 0) {
        call.cancel()
        break
      }
      delay(remaining)
    }
  }
  try {
    withTimeoutOrNull(60_000) {
      call.cancellable {
        file.outputStream().use { output ->
          val sink = HashingSink.sha256(output.sink())
          val source = object : ForwardingSource(response.body.source()) {
            override fun read(sink: Buffer, byteCount: Long): Long = try {
              super.read(sink, byteCount)
            } catch (failure: IOException) {
              throw TransferFailure("Download interrupted", failure)
            }
          }
          val count = source.copyToLimited(sink, size, { progress.set(System.nanoTime()) }) {
            throw TransferFailure("Download exceeds manifest size")
          }
          if (count != size || sink.hash.hex() != sha256) throw TransferFailure("Download does not match manifest")
          output.fd.sync()
        }
      }
    } ?: throw TransferFailure("Download timed out")
  } finally {
    watchdog.cancel()
  }
}
