package com.absinthe.libchecker.data.app.insight

import com.absinthe.libchecker.api.ApiManager
import com.absinthe.libchecker.api.request.rulesDocumentRequest
import com.absinthe.libchecker.domain.app.detail.insight.RemoteDocumentResult
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RulesDocumentFallbackTest {
  @Test
  fun discardsLargeErrorPageBeforeTryingTheNextMirror() = runBlocking {
    for (status in listOf(404, 503)) {
      val hosts = mutableListOf<String>()
      var readBytes = 0L
      var closed = false
      val errorSource = object : ForwardingSource(Buffer().write(ByteArray(2 * 1024 * 1024))) {
        override fun read(sink: Buffer, byteCount: Long): Long = super.read(sink, byteCount).also {
          if (it > 0) readBytes += it
        }
        override fun close() {
          closed = true
          super.close()
        }
      }.buffer()
      val errorBody = object : ResponseBody() {
        override fun contentType() = null
        override fun contentLength() = -1L
        override fun source() = errorSource
      }
      val client = OkHttpClient.Builder().addInterceptor { chain ->
        val host = chain.request().url.host
        hosts += host
        val response = Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
        if (host == "primary.test") {
          response.code(status).message("Unavailable").body(errorBody).build()
        } else {
          check(closed)
          response.code(200).message("OK").body("""{"revision":"backup"}""".toResponseBody()).build()
        }
      }.build()
      try {
        val repository = RemoteLibraryInsightRepository(ApiManager.retrofit.rulesDocumentRequest(client)) {
          listOf("https://primary.test/", "https://backup.test/")
        }
        val result = repository.getLookup("sdk-details/sdks/flutter/data/index.json")
        assertEquals("backup", (result as RemoteDocumentResult.Success).value["revision"]?.jsonPrimitive?.content)
        assertEquals(listOf("primary.test", "backup.test"), hosts)
        assertTrue(closed)
        assertEquals("HTTP $status error bytes read", 0L, readBytes)
      } finally {
        client.dispatcher.executorService.shutdown()
      }
    }
  }
}
