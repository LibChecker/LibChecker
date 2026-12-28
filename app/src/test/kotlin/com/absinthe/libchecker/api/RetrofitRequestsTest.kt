package com.absinthe.libchecker.api

import com.absinthe.libchecker.BuildConfig
import com.absinthe.libchecker.api.request.NetworkFailure
import com.absinthe.libchecker.data.about.AndroidGitHubContributorsRepository
import com.absinthe.libchecker.domain.settings.repository.GitHubCredentialsRepository
import java.net.SocketTimeoutException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.buffer

class RetrofitRequestsTest {
  private fun requests(reply: (Request) -> Response) = RetrofitRequests(
    ApiManager.okHttpClient.newBuilder().addInterceptor { reply(it.request()) }.build()
  )

  private fun Request.respond(code: Int, text: String) = Response.Builder()
    .request(this)
    .protocol(Protocol.HTTP_1_1)
    .code(code)
    .message("test")
    .body(text.toResponseBody("text/plain; charset=utf-8".toMediaType()))
    .build()

  private fun fixture(name: String) = requireNotNull(javaClass.getResource("/json/$name.json")).readText()

  @Test fun rawDocumentsKeepTheirPathsAndDoNotReceiveGitHubCredentials() = runBlocking {
    val urls = mutableListOf<Request>()
    val api = requests {
      urls.add(it)
      val name = when {
        it.url.encodedPath.endsWith("/manifest.json") -> "rules"
        it.url.encodedPath.endsWith("/stable.json") -> "update"
        else -> "detail"
      }
      it.respond(200, fixture(name))
    }
    assertEquals(50, api.requestV5Manifest("https://example.com/rules-data/manifest.json").dataVersion)
    assertEquals(2955, api.requestAppUpdateInfo("stable", "Bearer test").app.versionCode)
    api.requestDirectAppUpdateInfo("stable")
    api.requestFallbackAppUpdateInfo("stable")
    api.requestLibDetail("https://example.com/v4/", "services-libs/regex", "a/b c+?#")
    assertEquals("https://api.github.com/repos/LibChecker/assets/contents/stable.json?ref=main", urls[1].url.toString())
    assertEquals("application/vnd.github.raw", urls[1].header("Accept"))
    assertEquals("Bearer test", urls[1].header("Authorization"))
    assertEquals("raw.githubusercontent.com", urls[2].url.host)
    assertEquals("gh.absinthe.life", urls[3].url.host)
    assertEquals("/v4/services-libs/regex/a/b%20c+%3F%23.json", urls[4].url.encodedPath)
    for (request in urls.drop(2)) {
      assertNull(request.header("Authorization"))
      assertEquals(BuildConfig.APPLICATION_ID, request.header("Referer"))
    }
  }

  @Test fun jsonErrorsAreClosedWithoutBufferingOrExposingResponseContent() = runBlocking {
    var closed = false
    val input = object : okio.ForwardingSource(okio.Buffer()) {
      override fun read(sink: okio.Buffer, byteCount: Long): Long = error("Unexpected error body read")
      override fun close() {
        closed = true
        super.close()
      }
    }.buffer()
    val api = requests {
      it.respond(404, "").newBuilder().body(input.asResponseBody()).build()
    }
    val error = assertFailsWith<NetworkFailure.Http> { api.requestV5Manifest("https://example.com/manifest.json") }
    assertEquals(404, error.status)
    assertTrue(closed)
  }

  @Test fun distributionUsesTheExistingEndpointAndAcceptsUnknownFields() = runBlocking {
    val calls = mutableListOf<Request>()
    val api = requests {
      calls.add(it)
      it.respond(200, """[{"name":"Test","version":"16","apiLevel":36,"distributionPercentage":0.1,"url":"test","descriptionBlocks":[],"newField":true}]""")
    }
    assertEquals(36, api.requestDistribution().single().apiLevel)
    assertEquals(ApiUrls.ANDROID_VERSION_DISTRIBUTION_URL, calls.single().url.toString())
  }

  @Test fun distinguishesHttpTransportAndInvalidResponses() = runBlocking {
    val api = requests {
      when (it.url.pathSegments.last()) {
        "timeout" -> throw SocketTimeoutException()

        "invalid" -> it.respond(200, "{")

        "empty" -> it.respond(204, "")

        else -> it.respond(403, "not JSON").newBuilder()
          .header("X-RateLimit-Limit", "60")
          .header("X-RateLimit-Remaining", "0")
          .header("X-RateLimit-Reset", "123")
          .build()
      }
    }
    val failure = assertFailsWith<NetworkFailure.Http> { api.requestRepoInfo("a", "forbidden", null) }
    assertEquals(403, failure.status)
    assertEquals(listOf("60", "0", "123"), listOf(failure.rateLimit, failure.remaining, failure.reset))
    assertFailsWith<NetworkFailure.Transport> { api.requestRepoInfo("a", "timeout", null) }
    for (repo in listOf("invalid", "empty")) {
      assertFailsWith<NetworkFailure.InvalidResponse> { api.requestRepoInfo("a", repo, null) }
    }
  }

  @Test fun authenticatedContributorFailureRestartsPaginationWithoutToken() = runBlocking {
    val credentials = object : GitHubCredentialsRepository {
      override var token = "test"
      override val version = 1
      override fun authorizationHeaderFor(url: String) = "Bearer test"
    }
    val calls = mutableListOf<Request>()
    val page = List(100) { """{"login":"user$it","contributions":1}""" }.joinToString(",", "[", "]")
    val api = requests {
      calls.add(it)
      when {
        it.url.queryParameter("page") == "1" -> it.respond(200, page)
        it.header("Authorization") != null -> it.respond(401, "")
        else -> it.respond(200, """[{"login":"last","contributions":2}]""")
      }
    }
    val developers = AndroidGitHubContributorsRepository(credentials, api).load()
    assertEquals(101, developers.size)
    assertEquals("last", developers.first().name)
    assertEquals(listOf("1", "2", "1", "2"), calls.map { it.url.queryParameter("page") })
    assertEquals(listOf("Bearer test", "Bearer test", null, null), calls.map { it.header("Authorization") })
    assertTrue(calls.all { it.url.queryParameter("anon") == "1" && it.url.queryParameter("per_page") == "100" })
    assertTrue(calls.all { it.header("X-GitHub-Api-Version") == "2022-11-28" && it.header("Accept") == "application/vnd.github+json" })
  }
}
