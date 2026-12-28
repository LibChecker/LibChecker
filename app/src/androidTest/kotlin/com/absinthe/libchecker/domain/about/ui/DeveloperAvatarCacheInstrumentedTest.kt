package com.absinthe.libchecker.domain.about.ui

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.SingletonImageLoader
import coil3.decode.DataSource
import coil3.request.SuccessResult
import com.absinthe.libchecker.domain.about.ui.view.developerAvatarRequest
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeveloperAvatarCacheInstrumentedTest {
  @Test
  fun expiredAvatarIsRefetchedAndTheFreshReplacementIsCached() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val loader = SingletonImageLoader.get(context)
    val requests = AtomicInteger()
    val colors = listOf(Color.RED, Color.BLUE).map { color ->
      val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
      ByteArrayOutputStream().use { output ->
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
        bitmap.recycle()
        output.toByteArray()
      }
    }
    ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
      val url = "http://127.0.0.1:${server.localPort}/avatar/${System.nanoTime()}"
      val key = "developer_avatar:$url"
      val worker = thread(isDaemon = true) {
        while (!server.isClosed) {
          val socket = runCatching {
            server.accept()
          }.getOrElse { e ->
            if (e !is SocketException) throw e
            if (server.isClosed) break else throw e
          }
          socket.use {
            val reader = it.getInputStream().bufferedReader()
            reader.lineSequence().first { line -> line.isEmpty() }
            val first = requests.incrementAndGet() == 1
            val body = colors[if (first) 0 else 1]
            val age = if (first) 0 else 3600
            // Exercise Coil's HTTP date parser against the app's resolved kotlinx-datetime.
            val date = ZonedDateTime.now(ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US))
            val headers = "HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nContent-Length: ${body.size}\r\n" +
              "Date: $date\r\nCache-Control: max-age=$age\r\nConnection: close\r\n\r\n"
            it.getOutputStream().apply {
              write(headers.toByteArray())
              write(body)
              flush()
            }
          }
        }
      }
      try {
        val request = developerAvatarRequest(context, url).size(2, 2).build()
        val sources = runBlocking { List(3) { (loader.execute(request) as SuccessResult).dataSource } }
        assertEquals(listOf(DataSource.NETWORK, DataSource.NETWORK, DataSource.DISK), sources)
        assertEquals(2, requests.get())
      } finally {
        server.close()
        worker.join(5000)
        assertTrue(!worker.isAlive)
        loader.diskCache?.remove(key)
      }
    }
  }
}
