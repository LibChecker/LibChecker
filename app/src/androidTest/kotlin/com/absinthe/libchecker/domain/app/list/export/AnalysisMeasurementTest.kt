package com.absinthe.libchecker.domain.app.list.export

import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinComposeEvidenceReader
import com.absinthe.libchecker.domain.app.buildmetadata.ZipBuildInput
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.utils.JsonUtil
import io.github.libchecker.kapk.visitAnnotations
import java.io.File
import java.io.FilterInputStream
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.decodeToSequence
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

class AnalysisMeasurementTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val args = InstrumentationRegistry.getArguments()

  private fun allocated() = requireNotNull(Debug.getRuntimeStat("art.gc.bytes-allocated")).toLong()

  private fun report(message: String) {
    instrumentation.sendStatus(0, Bundle().apply { putString("measurement", message) })
  }

  @Test
  fun concurrentDex() = runBlocking {
    val name = args.getString("dexPackage")
    assumeTrue(name != null)
    val app = instrumentation.targetContext.packageManager.getApplicationInfo(requireNotNull(name), 0)
    val apk = File(app.sourceDir)
    val active = AtomicLong()
    val peak = AtomicLong()
    val start = SystemClock.elapsedRealtime()
    val results = List(8) {
      async(Dispatchers.IO) {
        var annotations = 0L
        ZipFileCompat(apk).use { zip ->
          ZipBuildInput(zip).visitDex(null, null, {}, { error("Unreadable DEX") }) { dex ->
            val size = dex.containerSize
            val current = active.addAndGet(size)
            try {
              peak.updateAndGet { maxOf(it, current) }
              dex.visitAnnotations { annotations++ }.getOrThrow()
            } finally {
              active.addAndGet(-size)
            }
          }
        }
        annotations
      }
    }.awaitAll()
    check(peak.get() > 0 && active.get() == 0L && results.distinct().size == 1)
    val elapsed = SystemClock.elapsedRealtime() - start
    report("visitorBytes=$peak annotations=${results.first()} heapLimit=${Runtime.getRuntime().maxMemory()} ms=$elapsed")
  }

  @Test
  fun scan() {
    val names = args.getString("scanPackages")
    assumeTrue(names != null)
    for (name in names!!.split(',')) {
      val app = instrumentation.targetContext.packageManager.getApplicationInfo(name, 0)
      for (path in listOf(app.sourceDir) + app.splitSourceDirs.orEmpty()) {
        repeat(4) {
          val initialBytes = allocated()
          val start = SystemClock.elapsedRealtimeNanos()
          val zip = CountingZip(ZipFileCompat(File(path)))
          val result = zip.use { KotlinComposeEvidenceReader.readUsage(ZipBuildInput(it)) }
          val micros = (SystemClock.elapsedRealtimeNanos() - start) / 1000
          val allocatedBytes = allocated() - initialBytes
          report("$name ${File(path).name} us=$micros allocated=$allocatedBytes lists=${zip.lists} opens=${zip.opens} bytes=${zip.bytes} $result")
        }
      }
    }
  }

  @Test
  fun export() = runBlocking {
    val count = args.getString("exportCount")?.toInt()
    assumeTrue(count != null)
    val context = instrumentation.targetContext
    val koin = GlobalContext.get()
    val source = koin.get<ExportPackageSource>()
    val samples = args.getString("exportSamples", context.packageName).split(',').map {
      source.query(it, PackageManager.GET_META_DATA)
    }
    val packages = List(requireNotNull(count)) { samples[it % samples.size] }
    val installed = object : InstalledAppRepository by koin.get<InstalledAppRepository>() {
      override fun getApplicationList(forceUpdate: Boolean) = packages
    }
    val file = File.createTempFile("measure", ".lcapps", context.cacheDir)
    val runtime = Runtime.getRuntime()
    fun heap() = runtime.totalMemory() - runtime.freeMemory()
    fun collections() = Debug.getRuntimeStat("art.gc.gc-count")?.toLong() ?: 0L
    var peak = heap()
    val sampler = thread {
      runCatching {
        while (true) {
          peak = maxOf(peak, heap())
          Thread.sleep(20)
        }
      }.getOrElse { failure ->
        if (failure !is InterruptedException) throw failure
        return@thread
      }
    }
    try {
      val gc = collections()
      val initialBytes = allocated()
      val start = SystemClock.elapsedRealtime()
      val result = file.outputStream().use {
        LcAppsExporter.export(context, source, koin.get(), installed, koin.get(), it) {}
      }
      val elapsed = SystemClock.elapsedRealtime() - start
      val cycles = collections() - gc
      val allocatedBytes = allocated() - initialBytes
      sampler.interrupt()
      sampler.join()
      check(result.appCount == count)
      ZipFile(file).use { zip ->
        zip.getInputStream(zip.getEntry("apps.json")).use { input ->
          @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
          val reports = JsonUtil.json.decodeToSequence<ExportReport>(input).iterator()
          for (pkg in packages) check(reports.next().apkInfo.packageName == pkg.packageName)
          check(!reports.hasNext())
        }
      }
      report("count=$count ms=$elapsed heap=$peak allocated=$allocatedBytes gc=$cycles bytes=${file.length()} partial=${result.partialCount}")
    } finally {
      sampler.interrupt()
      sampler.join()
      file.delete()
    }
  }

  private class CountingZip(private val zip: IZipFile) : IZipFile by zip {
    var lists = 0
    var opens = 0
    var bytes = 0L

    override fun getZipEntries() = zip.getZipEntries().also { lists++ }

    override fun getInputStream(entry: ZipEntry): java.io.InputStream {
      opens++
      return object : FilterInputStream(zip.getInputStream(entry)) {
        override fun read() = super.read().also { if (it >= 0) bytes++ }
        override fun read(buffer: ByteArray, offset: Int, length: Int) = super.read(buffer, offset, length).also { if (it > 0) bytes += it }
      }
    }
  }
}
