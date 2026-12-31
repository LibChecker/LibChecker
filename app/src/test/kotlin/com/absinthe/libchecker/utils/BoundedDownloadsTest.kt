package com.absinthe.libchecker.utils

import com.absinthe.libchecker.api.SourceRace
import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.ByteString.Companion.toByteString
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class BoundedDownloadsTest {
  @get:Rule val temporary = TemporaryFolder()

  @Test
  fun localWriteFailureDoesNotRetryOtherSources() = runBlocking {
    val directory = temporary.newFolder()
    val destination = directory.resolve("result").apply { writeText("previous") }
    val urls = listOf("https://first.test/", "https://second.test/")
    val attempts = CopyOnWriteArrayList<String>()
    val data = "data".toByteArray()
    val client = OkHttpClient.Builder().addInterceptor { chain ->
      attempts.add(chain.request().url.toString())
      val staging = directory.listFiles()!!.single { it.extension == "part" }
      if (staging.isFile) check(staging.delete() && staging.mkdir())
      Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
        .code(200).message("OK").body(data.toResponseBody()).build()
    }.build()
    assertFailsWith<java.io.FileNotFoundException> {
      SourceRace().download(client, urls, destination, data.size.toLong(), data.toByteString().sha256().hex())
    }
    assertEquals(listOf(urls.first()), attempts.toList())
    assertEquals("previous", destination.readText())
  }

  @Test
  fun firstByteStopsHedgingButAnIdleBodyCanFailOver() = runBlocking {
    val paths = CopyOnWriteArrayList<String>()
    val data = ByteArray(32_768) { it.toByte() }
    val digest = data.toByteString().sha256().hex()
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val workers = Executors.newCachedThreadPool()
    val release = CountDownLatch(1)
    server.executor = workers
    server.createContext("/") { exchange ->
      exchange.use {
        val path = exchange.requestURI.path
        paths.add(path)
        exchange.sendResponseHeaders(200, data.size.toLong())
        val body = exchange.responseBody
        body.write(data, 0, 8192)
        body.flush()
        when (path) {
          "/progress" -> Thread.sleep(400)
          "/stall" -> release.await(4, TimeUnit.SECONDS)
          "/backup" -> release.countDown()
        }
        try {
          body.write(data, 8192, data.size - 8192)
        } catch (closed: IOException) {
          if (path != "/stall") throw closed
        }
      }
    }
    server.start()
    val client = OkHttpClient()
    val root = "http://127.0.0.1:${server.address.port}"
    val file = temporary.newFolder().resolve("result")
    suspend fun download(path: String) {
      SourceRace(200).download(client, listOf(root + path, "$root/backup"), file, data.size.toLong(), digest)
      assertContentEquals(data, file.readBytes())
    }
    try {
      download("/progress")
      download("/progress")
      assertEquals(listOf("/progress"), paths.toList())
      file.writeBytes(ByteArray(data.size))
      download("/stall")
      assertEquals(listOf("/progress", "/stall", "/backup"), paths.toList())
    } finally {
      release.countDown()
      server.stop(0)
      workers.shutdownNow()
      client.connectionPool.evictAll()
      client.dispatcher.executorService.shutdown()
    }
  }

  @Test
  fun onlyVerifiedFilesReplaceDestinationAndAttemptsAreCleaned() = runBlocking {
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val data = "data".toByteArray()
    val digest = data.toByteString().sha256().hex()
    server.createContext("/") { exchange ->
      val bytes = exchange.requestURI.path.substringAfterLast('/').toByteArray()
      exchange.sendResponseHeaders(200, if (exchange.requestURI.path.startsWith("/known")) bytes.size.toLong() else 0)
      exchange.use { exchange.responseBody.write(bytes) }
    }
    server.start()
    val client = OkHttpClient()
    try {
      for (mode in listOf("known", "chunked")) {
        val root = "http://127.0.0.1:${server.address.port}/$mode/"
        for (body in listOf("", "abc", "fake", "extra")) {
          val file = temporary.newFolder().resolve("download")
          file.writeText("previous")
          val race = SourceRace()
          assertFailsWith<IOException> { race.download(client, listOf(root + body), file, 4, digest) }
          assertEquals("previous", file.readText())
          race.download(client, listOf(root + body, root + "data"), file, 4, digest)
          assertContentEquals(data, file.readBytes())
          assertEquals(listOf(file), requireNotNull(file.parentFile).listFiles()!!.toList())
        }
      }
    } finally {
      server.stop(0)
      client.connectionPool.evictAll()
      client.dispatcher.executorService.shutdown()
    }
  }
}
