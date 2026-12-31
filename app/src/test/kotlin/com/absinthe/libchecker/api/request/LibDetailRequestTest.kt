package com.absinthe.libchecker.api.request

import com.absinthe.libchecker.api.ApiManager
import com.absinthe.libchecker.api.RetrofitRequests
import com.absinthe.libchecker.api.bean.LibDetailBean
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.data.app.loadDetail
import com.sun.net.httpserver.HttpServer
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.CancellationException
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class LibDetailRequestTest {
  @Test fun typedJsonBoundsDecodedBytesAndPreservesHttpErrors() {
    val limit = 2 * 1024 * 1024
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.createContext("/") { exchange ->
      val path = "/" + exchange.requestURI.path.split("/")[1]
      val size = if (path == "/exact") limit else limit + 1
      val body = """{"uuid":"test","data":[]}""".padEnd(size).encodeToByteArray()
      val gzip = path == "/gzip"
      if (gzip) exchange.responseHeaders.set("Content-Encoding", "gzip")
      exchange.sendResponseHeaders(if (path == "/missing") 404 else 200, if (path == "/known") size.toLong() else 0)
      exchange.use {
        val output = if (gzip) GZIPOutputStream(it.responseBody) else it.responseBody
        try {
          output.use { stream -> stream.write(body) }
        } catch (_: IOException) {
          // The client may close the connection as soon as it rejects a body.
        }
      }
    }
    server.start()
    try {
      val request = RetrofitRequests(ApiManager.okHttpClient)
      fun load(path: String) = runBlocking { request.requestLibDetail("http://127.0.0.1:${server.address.port}/", path, "lib") }
      assertEquals("test", load("exact").uuid)
      for (path in listOf("chunked", "gzip", "known")) {
        assertFailsWith<NetworkFailure.Transport>(path) { load(path) }
      }
      val error = assertFailsWith<NetworkFailure.Http> { load("missing") }
      assertEquals(404, error.status)
    } finally {
      server.stop(0)
    }
  }

  @Test fun usesSelectedRootAndLegacyPathsAndPropagatesFailuresForRetry() {
    val urls = mutableListOf<String>()
    var status = 200
    val client = OkHttpClient.Builder().addInterceptor { chain ->
      urls += chain.request().url.toString()
      Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
        .code(status).message("test").body("""{"uuid":"test","data":[]}""".toResponseBody()).build()
    }.build()
    val request = RetrofitRequests(client)
    val github = "https://raw.githubusercontent.com/LibChecker/LibChecker-Rules/v4/"
    val gitlab = "https://gitlab.com/zhaobozhen/LibChecker-Rules/-/raw/v4/"
    runBlocking {
      assertEquals("test", request.requestLibDetail(github, "native-libs", "libflutter.so").uuid)
      request.requestLibDetail(gitlab, "services-libs/regex", "com/google/firebase/Service")
    }
    assertEquals(listOf("${github}native-libs/libflutter.so.json", "${gitlab}services-libs/regex/com/google/firebase/Service.json"), urls)
    status = 404
    assertFailsWith<NetworkFailure.Http> {
      runBlocking { request.requestLibDetail(github, "native-libs", "missing") }
    }
    status = 200
    runBlocking { assertEquals("test", request.requestLibDetail(github, "native-libs", "missing").uuid) }
  }

  private class Request(private val failures: List<Exception>) : LibDetailRequest {
    val urls = mutableListOf<String>()
    override suspend fun requestLibDetail(root: String, categoryDir: String, libName: String): LibDetailBean {
      urls.add("$root$categoryDir/$libName.json")
      failures.getOrNull(urls.lastIndex)?.let { throw it }
      return LibDetailBean(emptyList(), "ok")
    }
  }

  private fun http(code: Int) = NetworkFailure.Http(code)

  @Test fun retriesOnlyTransientFailuresOnTheOtherOfficialSource() = runBlocking {
    for (error in listOf(http(429), http(500), http(503), NetworkFailure.Transport(SocketTimeoutException()))) {
      val request = Request(listOf(error))
      assertEquals("ok", request.loadDetail(Constants.REPO_GITLAB, "native-libs", "libLiteRt.so").uuid)
      assertEquals(
        listOf(
          "https://gitlab.com/zhaobozhen/LibChecker-Rules/-/raw/v4/native-libs/libLiteRt.so.json",
          "https://raw.githubusercontent.com/LibChecker/LibChecker-Rules/v4/native-libs/libLiteRt.so.json"
        ),
        request.urls
      )
    }
  }

  @Test fun doesNotSwitchOnSuccessNotFoundCancellationOrBadData() {
    val success = Request(emptyList())
    runBlocking { success.loadDetail(Constants.REPO_GITHUB, "native-libs", "lib.so") }
    assertEquals(1, success.urls.size)
    for (failure in listOf(http(404), http(403), NetworkFailure.InvalidResponse(EOFException()), NetworkFailure.InvalidResponse(SerializationException("bad content")), CancellationException())) {
      val request = Request(listOf(failure))
      assertFailsWith(failure::class) { runBlocking { request.loadDetail(Constants.REPO_GITHUB, "native-libs", "lib.so") } }
      assertEquals(1, request.urls.size)
    }
  }

  @Test fun apiIsLastAfterTwoTransientFailures() {
    val request = Request(listOf(http(429), http(502), http(503)))
    val failure = assertFailsWith<NetworkFailure.Http> {
      runBlocking { request.loadDetail(Constants.REPO_GITHUB, "services-libs/regex", "com/demo/Service") }
    }
    assertEquals(503, failure.status)
    assertEquals(3, request.urls.size)
    assertEquals("api.github.com", java.net.URI(request.urls.last()).host)
    assertEquals("https://gitlab.com/zhaobozhen/LibChecker-Rules/-/raw/v4/services-libs/regex/com/demo/Service.json", request.urls[1])
  }
}
