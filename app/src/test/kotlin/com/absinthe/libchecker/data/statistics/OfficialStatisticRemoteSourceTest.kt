package com.absinthe.libchecker.data.statistics

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OfficialStatisticRemoteSourceTest {

  @get:Rule
  val temporaryFolder = TemporaryFolder()

  @Test
  fun `accepts a chunked manifest at the limit and rejects one extra byte`() {
    val limit = 32 * 1024
    val json = """{"schemaVersion":1,"bundleVersion":7,"bundleSha256":"abc","bundleSize":3,"minimumAppVersionCode":0}"""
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
        return HttpOfficialStatisticRemoteSource(client, url, url)
      }
      assertEquals(7, runBlocking { source(limit).getManifest().bundleVersion })
      assertThrows(IOException::class.java) { runBlocking { source(limit + 1).getManifest() } }
    } finally {
      client.connectionPool.evictAll()
      client.dispatcher.executorService.shutdown()
      server.stop(0)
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
