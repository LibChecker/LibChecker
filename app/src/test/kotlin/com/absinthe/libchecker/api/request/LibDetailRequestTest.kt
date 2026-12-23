package com.absinthe.libchecker.api.request

import com.absinthe.libchecker.api.bean.LibDetailBean
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.data.app.loadDetail
import com.absinthe.libchecker.utils.JsonUtil
import com.squareup.moshi.JsonEncodingException
import java.io.EOFException
import java.net.SocketTimeoutException
import java.util.concurrent.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory

class LibDetailRequestTest {
  @Test fun usesSelectedRootAndLegacyPathsAndPropagatesFailuresForRetry() {
    val urls = mutableListOf<String>()
    var status = 200
    val client = OkHttpClient.Builder().addInterceptor { chain ->
      urls += chain.request().url.toString()
      Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
        .code(status).message("test").body("""{"uuid":"test","data":[]}""".toResponseBody()).build()
    }.build()
    val request = Retrofit.Builder().baseUrl("https://unused.example/").client(client)
      .addConverterFactory(MoshiConverterFactory.create(JsonUtil.moshi)).build().create(LibDetailRequest::class.java)
    val github = "https://raw.githubusercontent.com/LibChecker/LibChecker-Rules/v4/"
    val gitlab = "https://gitlab.com/zhaobozhen/LibChecker-Rules/-/raw/v4/"
    runBlocking {
      assertEquals("test", request.requestLibDetail(libraryDetailUrl(github, "native-libs", "libflutter.so")).uuid)
      request.requestLibDetail(libraryDetailUrl(gitlab, "services-libs/regex", "com/google/firebase/Service"))
    }
    assertEquals(listOf("${github}native-libs/libflutter.so.json", "${gitlab}services-libs/regex/com/google/firebase/Service.json"), urls)
    status = 404
    assertThrows(HttpException::class.java) {
      runBlocking { request.requestLibDetail(libraryDetailUrl(github, "native-libs", "missing")) }
    }
    status = 200
    runBlocking { assertEquals("test", request.requestLibDetail(libraryDetailUrl(github, "native-libs", "missing")).uuid) }
  }

  private class Request(private val failures: List<Exception>) : LibDetailRequest {
    val urls = mutableListOf<String>()
    override suspend fun requestLibDetail(url: String, referer: String): LibDetailBean {
      urls.add(url)
      failures.getOrNull(urls.lastIndex)?.let { throw it }
      return LibDetailBean(emptyList(), "ok")
    }
  }

  private fun http(code: Int) = HttpException(retrofit2.Response.error<LibDetailBean>(code, "".toResponseBody()))

  @Test fun retriesOnlyTransientFailuresOnTheOtherOfficialSource() = runBlocking {
    for (error in listOf(http(429), http(500), http(503), SocketTimeoutException())) {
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
    for (failure in listOf(http(404), http(403), EOFException(), JsonEncodingException("bad content"), CancellationException())) {
      val request = Request(listOf(failure))
      assertThrows(failure.javaClass) { runBlocking { request.loadDetail(Constants.REPO_GITHUB, "native-libs", "lib.so") } }
      assertEquals(1, request.urls.size)
    }
  }

  @Test fun mirrorFailureEndsTheRequestWithoutRetryLoop() {
    val request = Request(listOf(http(429), http(502)))
    val failure = assertThrows(HttpException::class.java) {
      runBlocking { request.loadDetail(Constants.REPO_GITHUB, "services-libs/regex", "com/demo/Service") }
    }
    assertEquals(502, failure.code())
    assertEquals(2, request.urls.size)
    assertEquals("https://gitlab.com/zhaobozhen/LibChecker-Rules/-/raw/v4/services-libs/regex/com/demo/Service.json", request.urls.last())
  }
}
