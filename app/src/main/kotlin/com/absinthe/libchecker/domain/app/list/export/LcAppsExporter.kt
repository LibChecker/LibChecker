package com.absinthe.libchecker.domain.app.list.export

import android.content.Context
import android.content.pm.PackageInfo
import android.os.SystemClock
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import java.io.OutputStream
import java.util.Date
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import timber.log.Timber

object LcAppsExporter {

  suspend fun export(
    context: Context,
    packageSource: ExportPackageSource,
    icons: ExportIconSource,
    installedAppRepository: InstalledAppRepository,
    buildAppExportNativeLibraries: BuildAppExportNativeLibrariesUseCase,
    outputStream: OutputStream,
    progress: suspend (Int) -> Unit
  ): ExportResult = withContext(Dispatchers.IO) {
    val exportStartedAt = SystemClock.elapsedRealtime()
    val appContext = context.applicationContext
    val packages = installedAppRepository.getApplicationList()
    // Scale the window down on smaller heaps. This is a scheduling heuristic,
    // since DEX and icon allocations vary by package.
    val parallelism = (Runtime.getRuntime().maxMemory() / (64L * 1024 * 1024)).coerceIn(1L, 8L).toInt()
    val profiler = ExportProfiler(packages.size)
    currentCoroutineContext().ensureActive()
    if (packages.isEmpty()) throw NoAppsToExport()
    var partialCount = 0
    var completed = 0
    var lastProgress = -1
    suspend fun updateProgress(value: Int) {
      currentCoroutineContext().ensureActive()
      if (value != lastProgress) {
        lastProgress = value
        progress(value)
      }
    }

    updateProgress(0)
    LcAppsArchiveWriter(outputStream).use { archive ->
      val iconEntries = profiler.measure(ExportStage.ICONS) {
        writeIcons(icons, archive, packages, parallelism, profiler) {
          completed++
          updateProgress(completed * 40 / packages.size)
        }
      }

      archive.writeReports { jsonWriter ->
        val analyzedAt = Date(System.currentTimeMillis()).toIsoString()
        processInOrder(packages, parallelism, { index, packageInfo ->
          buildReport(
            context = appContext,
            packageSource = packageSource,
            buildAppExportNativeLibraries = buildAppExportNativeLibraries,
            basePackageInfo = packageInfo,
            iconEntry = iconEntries[index],
            analyzedAt = analyzedAt,
            profiler = profiler
          )
        }) { report ->
          profiler.measure(ExportStage.WRITE_JSON) {
            writeReport(jsonWriter, report.report)
            if (report.partial) partialCount++
          }
          completed++
          updateProgress(40 + (completed - packages.size) * 55 / packages.size)
        }
      }
    }
    updateProgress(99)
    Timber.i(
      "LcApps archive finished appCount=${packages.size} total=${SystemClock.elapsedRealtime() - exportStartedAt}ms ${profiler.summary()}"
    )

    ExportResult(packages.size, partialCount)
  }

  private suspend fun writeIcons(
    icons: ExportIconSource,
    archive: LcAppsArchiveWriter,
    packages: List<PackageInfo>,
    parallelism: Int,
    profiler: ExportProfiler,
    onIconProcessed: suspend () -> Unit
  ): List<IconEntry?> {
    val entries = MutableList<IconEntry?>(packages.size) { null }

    processInOrder(packages, parallelism, { index, packageInfo ->
      encodeIcon(icons, index, packageInfo, profiler)
    }) { icon ->
      if (icon != null) {
        entries[icon.index] = profiler.measure(ExportStage.ICON_WRITE) {
          archive.writeIcon(icon.packageName, icon.index, icon.bytes)
        }
      }
      onIconProcessed()
    }

    return entries
  }

  // Bound both active work and completed results waiting for the single ZIP writer.
  internal suspend fun <P, T> processInOrder(
    packages: List<P>,
    limit: Int,
    prepare: suspend (Int, P) -> T,
    consume: suspend (T) -> Unit
  ) = coroutineScope {
    require(limit > 0)
    val pending = ArrayDeque<Deferred<T>>()
    for ((index, pkg) in packages.withIndex()) {
      currentCoroutineContext().ensureActive()
      pending.addLast(async { prepare(index, pkg) })
      if (pending.size == limit) consume(pending.removeFirst().await())
    }
    while (pending.isNotEmpty()) {
      currentCoroutineContext().ensureActive()
      consume(pending.removeFirst().await())
    }
  }

  private suspend fun encodeIcon(
    icons: ExportIconSource,
    index: Int,
    packageInfo: PackageInfo,
    profiler: ExportProfiler
  ): EncodedIcon? {
    currentCoroutineContext().ensureActive()
    val appInfo = packageInfo.applicationInfo ?: return null
    val startedAt = SystemClock.elapsedRealtime()
    return try {
      val bytes = profiler.measure(ExportStage.ICON_ENCODE) {
        icons.png(appInfo)
      }
      val duration = SystemClock.elapsedRealtime() - startedAt
      if (duration >= SLOW_ICON_THRESHOLD_MS) {
        Timber.i("LcApps slow icon package=${packageInfo.packageName} duration=${duration}ms")
      }
      EncodedIcon(
        index = index,
        packageName = packageInfo.packageName,
        bytes = bytes
      )
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
      throw cancelled
    } catch (failure: Exception) {
      Timber.w(failure, "Failed to export icon: ${packageInfo.packageName}")
      null
    }
  }

  private const val SLOW_ICON_THRESHOLD_MS = 500L
  data class ExportResult(val appCount: Int, val partialCount: Int)
  private data class EncodedIcon(
    val index: Int,
    val packageName: String,
    val bytes: ByteArray
  )
}
