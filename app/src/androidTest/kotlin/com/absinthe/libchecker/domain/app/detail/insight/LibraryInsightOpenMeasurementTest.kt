package com.absinthe.libchecker.domain.app.detail.insight

import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.TextView
import androidx.core.view.descendants
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.api.ApiManager
import com.absinthe.libchecker.api.bean.LibDetailBean
import com.absinthe.libchecker.api.request.rulesDocumentRequest
import com.absinthe.libchecker.data.app.insight.RemoteLibraryInsightRepository
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_PACKAGE_NAME
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.domain.app.detail.ui.AppDetailActivity
import com.absinthe.libchecker.domain.app.detail.ui.dialog.LibDetailDialogFragment
import com.absinthe.libchecker.domain.app.repository.LibraryDetailRepository
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import okhttp3.Cache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koin.core.context.GlobalContext
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module

class LibraryInsightOpenMeasurementTest {
  @Test
  fun measuresColdAndWarmCatalogOnFirstVisibleInsight() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val expectedReads = InstrumentationRegistry.getArguments().getString("expectedCatalogReads")?.toInt() ?: 1
    val digest = context.assets.open("statistics/v1/catalog.json").use {
      MessageDigest.getInstance("SHA-256").digest(it.readBytes()).joinToString("") { byte -> "%02x".format(byte) }
    }
    val intent = Intent(context, AppDetailActivity::class.java).putExtra(EXTRA_PACKAGE_NAME, context.packageName)
    val directory = File(context.cacheDir, "insight-measure-${UUID.randomUUID()}")
    try {
      Cache(directory, 1024 * 1024).use { cache ->
        ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { server ->
          val networkReads = AtomicInteger()
          val worker = thread(isDaemon = true) { serveDocuments(server, networkReads) }
          try {
            val root = "http://127.0.0.1:${server.localPort}/"
            val client = ApiManager.okHttpClient.newBuilder().cache(cache).build()
            val remote = RemoteLibraryInsightRepository(ApiManager.retrofit.rulesDocumentRequest(client)) { listOf(root) }
            val reads = AtomicInteger()
            val counted = object : LibraryInsightRepository by remote {
              override suspend fun getCatalog(): RemoteDocumentResult<LibraryInsightCatalog> {
                reads.incrementAndGet()
                return remote.getCatalog()
              }
            }
            val koin = GlobalContext.get()
            val oldInsights = koin.get<LibraryInsightRepository>()
            val oldDetails = koin.get<LibraryDetailRepository>()
            val fixture = object : LibraryDetailRepository by oldDetails {
              override suspend fun requestLibraryDetail(categoryDir: String, libPath: String) = LibDetailBean(
                listOf(LibDetailBean.Data("en", LibDetailBean.DataBean("Test library", "Team", emptyList(), "Description", ""))),
                LIBRARY_UUID
              )
            }
            try {
              loadKoinModules(
                module {
                  single<LibraryInsightRepository> { counted }
                  single<LibraryDetailRepository> { fixture }
                }
              )
              ActivityScenario.launch<AppDetailActivity>(intent).use { scenario ->
                awaitPackage(scenario)
                // Warm up activity, APK probing and first dialog inflation independently of HTTP cache state.
                openAndMeasure(scenario, digest)
                repeat(3) { run ->
                  cache.evictAll()
                  for (cold in listOf(true, false)) {
                    val before = reads.get()
                    val netBefore = networkReads.get()
                    val millis = openAndMeasure(scenario, digest)
                    val catalogReads = reads.get() - before
                    val catalogNetworkReads = networkReads.get() - netBefore
                    println("INSIGHT_OPEN run=$run cold=$cold catalogReads=$catalogReads catalogNetworkReads=$catalogNetworkReads elapsedMs=$millis")
                    assertEquals(expectedReads, catalogReads)
                    assertEquals(if (cold) 1 else 0, catalogNetworkReads)
                  }
                }
              }
            } finally {
              loadKoinModules(
                module {
                  single<LibraryInsightRepository> { oldInsights }
                  single<LibraryDetailRepository> { oldDetails }
                }
              )
            }
          } finally {
            server.close()
            worker.join(5000)
            assertTrue("Fixture server did not stop", !worker.isAlive)
          }
        }
      }
    } finally {
      directory.deleteRecursively()
    }
  }

  private fun awaitPackage(scenario: ActivityScenario<AppDetailActivity>) {
    val deadline = SystemClock.elapsedRealtime() + 15_000
    var ready = false
    while (!ready && SystemClock.elapsedRealtime() < deadline) {
      scenario.onActivity { activity ->
        ready = activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && !activity.supportFragmentManager.isStateSaved &&
          ViewModelProvider(activity)[DetailViewModel::class.java].isPackageInfoAvailable()
      }
      if (!ready) SystemClock.sleep(20)
    }
    assertTrue("App detail did not finish loading", ready)
  }

  private fun openAndMeasure(scenario: ActivityScenario<AppDetailActivity>, expected: String): Double {
    val drawn = CountDownLatch(1)
    lateinit var dialog: LibDetailDialogFragment
    var start = 0L
    var visible = 0L
    scenario.onActivity {
      dialog = LibDetailDialogFragment.newInstance("libfixture.so", NATIVE, isValidLib = true, enableLibraryInsight = true)
      start = SystemClock.elapsedRealtimeNanos()
      dialog.showNow(it.supportFragmentManager, "measurement")
      val root = dialog.requireView() as ViewGroup
      root.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
          if (root.descendants.filterIsInstance<TextView>().any { view ->
              view.isShown && view.text.contains(expected) && view.getGlobalVisibleRect(Rect())
            }
          ) {
            visible = SystemClock.elapsedRealtimeNanos()
            root.viewTreeObserver.removeOnPreDrawListener(this)
            drawn.countDown()
          }
          return true
        }
      })
    }
    try {
      assertTrue("SDK content never became visible", drawn.await(15, TimeUnit.SECONDS))
      return (visible - start) / 1e6
    } finally {
      scenario.onActivity { dialog.dismissNow() }
    }
  }

  private fun serveDocuments(server: ServerSocket, networkReads: AtomicInteger) {
    while (!server.isClosed) {
      val socket = try {
        server.accept()
      } catch (e: SocketException) {
        if (server.isClosed) return else throw e
      }
      socket.use {
        val reader = it.getInputStream().bufferedReader()
        val path = reader.readLine().split(' ')[1]
        while (!reader.readLine().isNullOrEmpty()) { }
        val body = when (path) {
          "/sdk-details/catalog.json" -> {
            networkReads.incrementAndGet()
            """{"schema_version":1,"entries":[{"sdk_id":"fixture","library_uuids":["$LIBRARY_UUID"],"definition":"sdk-details/sdks/fixture/definition.json"}]}"""
          }

          "/sdk-details/sdks/fixture/definition.json" -> DEFINITION

          else -> error("Unexpected fixture path $path")
        }.toByteArray()
        val headers = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\n" +
          "Cache-Control: max-age=3600\r\nConnection: close\r\n\r\n"
        it.getOutputStream().apply {
          write(headers.toByteArray())
          write(body)
          flush()
        }
      }
    }
  }

  private companion object {
    const val LIBRARY_UUID = "AAAAAAAA-0000-4000-8000-BBBBBBBBBBBB"
    val DEFINITION = """
      {"schema_version":2,"sdk_id":"fixture","target_uuids":["$LIBRARY_UUID"],
       "probes":[{"id":"asset","source":{"operator":"package_file","file_name":"catalog.json","archive_paths":["assets/statistics/v1/catalog.json"]},
       "reader":{"operator":"file_sha256","max_bytes_per_file":65536,"max_total_bytes":65536},
       "captures":[{"output":"digest","type":"sha256","max_results":1}]}],
       "presentation":{"summary":[{"label":{"default":"Digest"},"source":"digest","max_values":1}]}}
    """.trimIndent()
  }
}
