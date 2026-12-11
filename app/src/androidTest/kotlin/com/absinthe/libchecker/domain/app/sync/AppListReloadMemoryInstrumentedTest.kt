package com.absinthe.libchecker.domain.app.sync

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.data.app.AndroidAppListItemFactory
import com.absinthe.libchecker.data.app.LocalAppListRepository
import com.absinthe.libchecker.database.LCDatabase
import com.absinthe.libchecker.domain.app.list.usecase.InitializeAppListUseCase
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import java.io.File
import java.lang.reflect.Proxy
import java.util.UUID
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppListReloadMemoryInstrumentedTest {
  @Test
  fun sampleLargeListReload() = runBlocking {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    val template = context.packageManager.getPackageInfo(context.packageName, 0)
    // Distinct package identities backed by one real APK keep the scanner workload repeatable.
    val packages = List(2000) { index ->
      PackageInfo().apply {
        packageName = "fixture.app$index"
        versionName = "new-$index"
        firstInstallTime = template.firstInstallTime
        lastUpdateTime = template.lastUpdateTime
        applicationInfo = ApplicationInfo(checkNotNull(template.applicationInfo)).apply {
          packageName = "fixture.app$index"
          nonLocalizedLabel = "Fixture application $index"
        }
      }
    }
    val type = InstalledAppRepository::class.java
    val installed = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ ->
      check(method.name == "getApplicationList")
      packages
    } as InstalledAppRepository
    val name = "reload-memory-${UUID.randomUUID()}.db"
    val database = LCDatabase.openDatabase(name)
    try {
      val factory = AndroidAppListItemFactory(context)
      val old = factory.create(template, true)
      database.lcDao().insert(packages.map { old.copy(packageName = it.packageName, versionName = "before-reload") })
      val rows = LocalAppListRepository(database.lcDao())
      val initialize = InitializeAppListUseCase(installed, rows, factory)
      val runtime = Runtime.getRuntime()
      val statm = File("/proc/self/statm")
      val pageSize = Os.sysconf(OsConstants._SC_PAGESIZE)
      fun rssBytes(): Long = statm.readText().substringAfter(' ').substringBefore(' ').toLong() * pageSize
      fun heapBytes(): Long = runtime.totalMemory() - runtime.freeMemory()
      runtime.gc()
      val startHeap = heapBytes()
      val startRss = rssBytes()
      var peakHeap = startHeap
      var peakRss = startRss
      var samples = 0
      val sampler = thread(name = "reload-memory-sampler") {
        try {
          while (!Thread.currentThread().isInterrupted) {
            peakHeap = maxOf(peakHeap, heapBytes())
            peakRss = maxOf(peakRss, rssBytes())
            samples++
            Thread.sleep(5)
          }
        } catch (_: InterruptedException) {
          // The measured reload finished.
        }
      }
      val start = SystemClock.elapsedRealtime()
      try {
        assertTrue(initialize {})
      } finally {
        sampler.interrupt()
        sampler.join()
      }
      val elapsed = SystemClock.elapsedRealtime() - start
      assertTrue(samples > 0)
      val reloaded = rows.getItems().associateBy { it.packageName }
      assertEquals(packages.size, reloaded.size)
      for (info in packages) {
        assertEquals(info.packageName, info.versionName, reloaded.getValue(info.packageName).versionName)
      }
      println("APP_LIST_RELOAD rows=${packages.size} samples=$samples elapsedMs=$elapsed heapBeforeBytes=$startHeap heapPeakBytes=$peakHeap rssBeforeBytes=$startRss rssPeakBytes=$peakRss")
    } finally {
      database.close()
      context.deleteDatabase(name)
    }
  }
}
