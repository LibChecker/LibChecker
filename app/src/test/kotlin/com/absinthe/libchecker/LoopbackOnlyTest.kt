package com.absinthe.libchecker

import java.net.Proxy
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import okhttp3.OkHttpClient
import okhttp3.Request

class LoopbackOnlyTest {
  @Test
  fun localFixturesConnectDirectly() {
    for (host in listOf("127.0.0.1", "localhost", "[::1]")) {
      assertEquals(listOf(Proxy.NO_PROXY), LoopbackOnly.select(URI("http://$host:1234/")))
    }
  }

  @Test
  fun externalRequestsFailBeforeDnsWithoutExposingCredentialsOrPaths() {
    val client = OkHttpClient.Builder()
      .proxySelector(LoopbackOnly)
      .dns { error("Unexpected DNS query") }
      .build()
    val request = Request.Builder().url("https://localhost.example.org/private?token=secret").build()
    val error = assertFailsWith<AssertionError> { client.newCall(request).execute().close() }
    assertEquals("Unexpected network request to https://localhost.example.org", error.message)
  }
}
