package com.absinthe.libchecker.data.app.update

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.api.RetrofitRequests
import com.absinthe.libchecker.domain.app.update.AppUpdateChannel
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidAppUpdateRepositoryInstrumentedTest {

  @Test
  fun usesApiOnlyAfterRawAndProxyFail() = runBlocking {
    val hosts = mutableListOf<String>()
    var directAvailable = true
    var malformed = false
    var proxyAvailable = true
    val client = OkHttpClient.Builder().addInterceptor { chain ->
      val request = chain.request()
      hosts += request.url.host
      val direct = request.url.host == "raw.githubusercontent.com"
      val unavailable = (request.url.host == "gh.absinthe.life" && !proxyAvailable) || (direct && !directAvailable)
      Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(if (unavailable) 503 else 200)
        .message("test")
        .body((if (malformed && direct) "{" else UPDATE_JSON).toResponseBody("application/json".toMediaType()))
        .build()
    }.build()
    val request = RetrofitRequests(client)
    val repository = AndroidAppUpdateRepository(
      credentials = org.koin.core.context.GlobalContext.get().get(),
      context = InstrumentationRegistry.getInstrumentation().targetContext,
      request = request
    )

    assertEquals(3000, repository.requestUpdateInfo(AppUpdateChannel.CI)?.app?.versionCode)
    assertEquals(listOf("raw.githubusercontent.com"), hosts)

    hosts.clear()
    directAvailable = false
    assertEquals(3000, repository.requestUpdateInfo(AppUpdateChannel.CI)?.app?.versionCode)
    assertEquals(listOf("raw.githubusercontent.com", "gh.absinthe.life"), hosts)

    hosts.clear()
    directAvailable = true
    proxyAvailable = false
    malformed = true
    assertEquals(3000, repository.requestUpdateInfo(AppUpdateChannel.CI)?.app?.versionCode)
    assertEquals(listOf("gh.absinthe.life", "raw.githubusercontent.com", "api.github.com"), hosts)
  }

  private companion object {
    const val UPDATE_JSON = """{"app":{"version":"2.5.6","versionCode":3000,"extra":{"target":37,"min":24,"compile":37,"packageSize":1},"link":"https://example.com/app.apk","note":null}}"""
  }
}
