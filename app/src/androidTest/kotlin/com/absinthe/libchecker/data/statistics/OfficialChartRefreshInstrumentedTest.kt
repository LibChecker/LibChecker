package com.absinthe.libchecker.data.statistics

import android.content.Context
import androidx.lifecycle.ViewModelStore
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticDefinition
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticRemoteManifest
import com.absinthe.libchecker.domain.statistics.chart.presentation.ChartViewModel
import com.absinthe.libchecker.domain.statistics.chart.usecase.ValidateStatisticCatalogUseCase
import com.absinthe.libchecker.domain.statistics.chart.usecase.ValidateStatisticSvgUseCase
import com.absinthe.libchecker.utils.extensions.sha256
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

class OfficialChartRefreshInstrumentedTest {
  @Test
  fun repairsMissingIconAndKeepsPublishedChartsReadableAcrossRefreshes() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val root = Files.createTempDirectory(context.cacheDir.toPath(), "chart-refresh").toFile()
    try {
      val store = OfficialStatisticBundleStore(root, ValidateStatisticCatalogUseCase(), ValidateStatisticSvgUseCase())
      val remote = TestRemote()
      val source = OfficialStatisticCatalogDataSource(remote, store, 1)
      val initial = requireNotNull(source.refreshStatistics())
      val icon = File(requireNotNull(initial.single().icon.localPath))
      assertEquals(initial, source.refreshStatistics())
      assertEquals(1, remote.downloads.get())

      assertTrue(icon.delete())
      val repairs = List(4) { async { source.refreshStatistics() } }.awaitAll()
      val repaired = requireNotNull(repairs.first())
      assertTrue(repairs.all { it == repaired })
      val repairedIcon = File(requireNotNull(repaired.single().icon.localPath))
      assertEquals(SVG, repairedIcon.readText())
      assertEquals(2, remote.downloads.get())

      remote.revision = 2
      remote.failDownload = true
      assertNull(source.refreshStatistics())
      assertFalse(store.downloadFile.exists())
      assertEquals(repaired, source.getCachedStatistics())

      remote.failDownload = false
      val updated = requireNotNull(source.refreshStatistics())
      assertEquals(2, updated.single().revision)
      assertEquals(SVG, repairedIcon.readText())
      assertEquals(updated, source.getCachedStatistics())
    } finally {
      root.deleteRecursively()
    }
    Unit
  }

  @Test
  fun truncatedIconIsRepairedWithTheSameManifest() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val root = Files.createTempDirectory(context.cacheDir.toPath(), "chart-truncated").toFile()
    try {
      val store = OfficialStatisticBundleStore(root, ValidateStatisticCatalogUseCase(), ValidateStatisticSvgUseCase())
      val remote = TestRemote()
      val source = OfficialStatisticCatalogDataSource(remote, store, 1)
      val initial = requireNotNull(source.refreshStatistics()).single()
      File(requireNotNull(initial.icon.localPath)).writeText(SVG.substringBefore("<path"))
      val repaired = requireNotNull(source.refreshStatistics()).single()
      assertEquals(2, remote.downloads.get())
      assertEquals(SVG, File(requireNotNull(repaired.icon.localPath)).readText())
    } finally {
      root.deleteRecursively()
    }
    Unit
  }

  @Test
  fun repairedChartKeepsItsSavedPositionAcrossEditingAndReopening() = runBlocking {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    val root = Files.createTempDirectory(context.cacheDir.toPath(), "chart-selection").toFile()
    val prefs = context.getSharedPreferences(root.name, Context.MODE_PRIVATE)
    val models = ViewModelStore()
    try {
      val store = OfficialStatisticBundleStore(root, ValidateStatisticCatalogUseCase(), ValidateStatisticSvgUseCase())
      val source = OfficialStatisticCatalogDataSource(TestRemote(), store, 1)
      val official = requireNotNull(source.refreshStatistics()).single()
      val koin = GlobalContext.get()
      val builtIns = koin.get<BuiltInStatisticCatalogDataSource>()
      val builtIn = builtIns.getStatistics().first()
      val selections = SharedPreferencesStatisticSelectionStore(prefs)
      selections.setSelectedStatisticIds(listOf(official.id, builtIn.id))
      assertTrue(File(requireNotNull(official.icon.localPath)).delete())

      fun open(): ChartViewModel {
        lateinit var vm: ChartViewModel
        instrumentation.runOnMainSync {
          vm = with(koin) {
            ChartViewModel(get(), get(), get(), get(), DefaultStatisticCatalogRepository(builtIns, source, selections), get(), get(), get())
          }
          models.put("chart", vm)
        }
        return vm
      }
      val vm = open()
      withTimeout(10_000) { vm.statisticCatalogEditorState.first { it.selectedStatistics.map(StatisticDefinition::id) == listOf(builtIn.id) } }
      instrumentation.runOnMainSync { vm.openStatisticCatalogEditor() }
      val repaired = withTimeout(10_000) {
        vm.statisticCatalogEditorState.first { !it.isRefreshing && it.availableStatistics.any { def -> def.id == official.id } }
      }
      assertEquals(listOf(official.id, builtIn.id), repaired.selectedStatistics.map(StatisticDefinition::id))
      instrumentation.runOnMainSync { vm.moveStatistic(0, 1) }
      val reopened = open()
      val selected = withTimeout(10_000) { reopened.statisticCatalogEditorState.first { it.selectedStatistics.isNotEmpty() } }
      assertEquals(listOf(builtIn.id, official.id), selected.selectedStatistics.map(StatisticDefinition::id))
    } finally {
      instrumentation.runOnMainSync { models.clear() }
      context.deleteSharedPreferences(root.name)
      root.deleteRecursively()
    }
    Unit
  }

  private class TestRemote : OfficialStatisticRemoteSource {
    private val bundles = mapOf(1 to bundle(1), 2 to bundle(2))
    var revision = 1
    var failDownload = false
    val downloads = AtomicInteger()

    override suspend fun getManifest(): StatisticRemoteManifest {
      val bytes = bundles.getValue(revision)
      return StatisticRemoteManifest(1, revision, bytes.sha256().lowercase(), bytes.size.toLong(), 0)
    }

    override suspend fun downloadBundle(destination: File, manifest: StatisticRemoteManifest) {
      downloads.incrementAndGet()
      val bytes = bundles.getValue(revision)
      if (failDownload) {
        destination.writeBytes(bytes.copyOf(8))
        throw IOException("Interrupted transfer")
      }
      destination.writeBytes(bytes)
    }
  }

  private companion object {
    const val SVG = """<svg viewBox="0 0 24 24"><path d="M1 2L3 4"/></svg>"""

    fun bundle(revision: Int): ByteArray {
      val catalog = """
        {"schemaVersion":1,"definitions":[{"id":"official.test","revision":$revision,"source":"official",
          "title":{"translations":{"en":"Test"}},"icon":{"asset":"icons/test.svg"},
          "calculation":{"kind":"predicate","predicate":{"evidence":"target_sdk","operator":"equal",
            "value":{"integer":35},"matchedTitle":{"translations":{"en":"Yes"}},
            "unmatchedTitle":{"translations":{"en":"No"}}}}}]}
      """.trimIndent()
      val bytes = ByteArrayOutputStream()
      ZipOutputStream(bytes).use { zip ->
        for ((path, text) in mapOf("catalog.json" to catalog, "icons/test.svg" to SVG)) {
          zip.putNextEntry(ZipEntry(path))
          zip.write(text.encodeToByteArray())
          zip.closeEntry()
        }
      }
      return bytes.toByteArray()
    }
  }
}
