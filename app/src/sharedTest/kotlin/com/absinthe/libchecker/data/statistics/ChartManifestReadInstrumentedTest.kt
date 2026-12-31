package com.absinthe.libchecker.data.statistics

import com.absinthe.libchecker.api.SourceRace
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartManifestReadInstrumentedTest {
  @Test
  fun rejectsLargeManifestWithoutDrainingIt() {
    val body = TrackingBody()
    assertThrows(IOException::class.java) { runBlocking { source(body).getManifest() } }
    // The buffered source may prefetch one Okio segment from the transport.
    assertTrue("Read ${body.bytesRead} bytes", body.bytesRead in 32 * 1024L + 1..32 * 1024L + 8192)
    assertTrue(body.closed)
  }

  @Test
  fun cancellationAfterFirstChunkClosesTheBody() = runBlocking {
    lateinit var job: Deferred<Unit>
    val body = TrackingBody { job.cancel() }
    job = async(start = CoroutineStart.LAZY) { source(body).getManifest() }
    job.start()
    try {
      job.await()
      error("Expected cancellation")
    } catch (_: CancellationException) {
      assertEquals(1024L, body.bytesRead)
      assertTrue(body.closed)
    }
  }

  private fun source(body: ResponseBody): HttpOfficialStatisticRemoteSource {
    val client = OkHttpClient.Builder().addInterceptor { chain ->
      Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
        .code(200).message("OK").body(body).build()
    }.build()
    return HttpOfficialStatisticRemoteSource(client, SourceRace()) { listOf("https://example.com/") }
  }

  private class TrackingBody(onRead: () -> Unit = {}) : ResponseBody() {
    var bytesRead = 0L
    var closed = false
    private val input = object : ForwardingSource(Buffer().write(ByteArray(128 * 1024))) {
      override fun read(sink: Buffer, byteCount: Long): Long = super.read(sink, minOf(byteCount, 1024)).also { count ->
        if (count > 0) {
          bytesRead += count
          onRead()
        }
      }

      override fun close() {
        closed = true
        super.close()
      }
    }.buffer()

    override fun contentType(): MediaType? = null
    override fun contentLength() = -1L
    override fun source() = input
  }
}
