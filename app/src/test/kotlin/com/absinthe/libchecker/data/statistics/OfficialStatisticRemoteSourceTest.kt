package com.absinthe.libchecker.data.statistics

import com.absinthe.libchecker.api.SourceRace
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class OfficialStatisticRemoteSourceTest {

  @get:Rule
  val temporaryFolder = TemporaryFolder()

  @Test
  fun prefersCompatibleManifestWhenBothMirrorsHaveResponded() = runBlocking {
    val mirror = java.util.concurrent.CountDownLatch(1)
    val client = OkHttpClient.Builder().addInterceptor { chain ->
      val primary = chain.request().url.host == "first.test"
      if (primary) check(mirror.await(2, java.util.concurrent.TimeUnit.SECONDS)) else mirror.countDown()
      val version = if (primary) 7 else 8
      val minimum = if (primary) 0 else Long.MAX_VALUE
      val digest = "a".repeat(64)
      val json = """{"schemaVersion":1,"bundleVersion":$version,"bundleSha256":"$digest","bundleSize":3,"minimumAppVersionCode":$minimum}"""
      Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
        .code(200).message("OK").body(json.toResponseBody()).build()
    }.build()
    val remote = HttpOfficialStatisticRemoteSource(client, SourceRace(10)) { listOf("https://first.test/", "https://second.test/") }
    assertEquals(7, remote.getManifest().bundleVersion)
  }

  @Test
  fun `accepts a chunked manifest at the limit and rejects one extra byte`() {
    val limit = 32 * 1024
    val json = """{"schemaVersion":1,"bundleVersion":7,"bundleSha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","bundleSize":3,"minimumAppVersionCode":0}"""
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    for (length in listOf(limit, limit + 1)) {
      server.createContext("/$length") { exchange ->
        exchange.use {
          exchange.sendResponseHeaders(200, 0) // HTTP/1.1 chunked, no Content-Length.
          exchange.responseBody.write(json.padEnd(length).encodeToByteArray())
        }
      }
    }
    server.start()
    val client = OkHttpClient()
    try {
      fun source(length: Int): HttpOfficialStatisticRemoteSource {
        val url = "http://127.0.0.1:${server.address.port}/$length"
        return HttpOfficialStatisticRemoteSource(client, SourceRace()) { listOf("$url/") }
      }
      assertEquals(7, runBlocking { source(limit).getManifest().bundleVersion })
      assertFailsWith<IOException> { runBlocking { source(limit + 1).getManifest() } }
    } finally {
      client.connectionPool.evictAll()
      client.dispatcher.executorService.shutdown()
      server.stop(0)
    }
  }

  @Test
  fun revalidatesStableUrlsAndSkipsMirrorsOlderThanTheInstalledVersion() = runBlocking {
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val requests = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String?>>()
    server.createContext("/") { exchange ->
      exchange.use {
        val path = exchange.requestURI.toString()
        val etag = exchange.requestHeaders.getFirst("If-None-Match")
        requests.add(path to etag)
        val version = if (path.startsWith("/old/")) 5 else 7
        exchange.responseHeaders.set("Cache-Control", "max-age=600")
        exchange.responseHeaders.set("ETag", "\"$version\"")
        if (etag != null) {
          exchange.sendResponseHeaders(304, -1)
        } else {
          val digest = "a".repeat(64)
          val bytes = """{"schemaVersion":1,"bundleVersion":$version,"bundleSha256":"$digest","bundleSize":3,"minimumAppVersionCode":0}""".encodeToByteArray()
          exchange.sendResponseHeaders(200, bytes.size.toLong())
          exchange.responseBody.write(bytes)
        }
      }
    }
    server.start()
    val cache = Cache(temporaryFolder.newFolder(), 1024 * 1024)
    val client = OkHttpClient.Builder().cache(cache).build()
    try {
      val root = "http://127.0.0.1:${server.address.port}/"
      val source = HttpOfficialStatisticRemoteSource(client, SourceRace(), { 6 }) { listOf("${root}old/", "${root}new/") }
      repeat(2) { assertEquals(7, source.getManifest().bundleVersion) }
      assertEquals(listOf(null, null, "\"5\"", "\"7\""), requests.map { it.second })
      assertTrue(requests.none { '?' in it.first })
    } finally {
      server.stop(0)
      cache.close()
      client.connectionPool.evictAll()
      client.dispatcher.executorService.shutdown()
    }
  }

  @Test
  fun `accepts an existing download directory`() {
    val directory = temporaryFolder.newFolder("download")

    assertTrue(directory.ensureDirectoryExists())
  }

  @Test
  fun `creates a missing download directory`() {
    val directory = File(temporaryFolder.root, "nested/download")

    assertTrue(directory.ensureDirectoryExists())
    assertTrue(directory.isDirectory)
  }
}
