package com.absinthe.libchecker.domain.statistics.chart.source

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Looper
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.R
import com.absinthe.libchecker.api.bean.AndroidDistribution
import com.absinthe.libchecker.data.statistics.AndroidPackageChartSource
import com.absinthe.libchecker.data.statistics.BuiltInStatisticCatalogDataSource
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.statistics.chart.model.ChartResult
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticIconSpec
import com.absinthe.libchecker.domain.statistics.chart.presentation.ChartPresenter
import com.absinthe.libchecker.domain.statistics.chart.presentation.createChartRenderRequest
import com.absinthe.libchecker.domain.statistics.chart.presentation.matchPie
import com.absinthe.libchecker.domain.statistics.chart.ui.AndroidChartLabels
import com.absinthe.libchecker.domain.statistics.chart.usecase.MatchGroups
import com.github.mikephil.charting.charts.BarChart
import com.github.mikephil.charting.charts.PieChart
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class SharedChartDataSourceInstrumentedTest {
  @get:Rule
  val temporary = TemporaryFolder(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)

  @Test
  fun marketDistributionRefreshesOnMainThreadAndFormatsPercentages() = runBlocking {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme)
    lateinit var chart: BarChart
    instrumentation.runOnMainSync {
      chart = object : BarChart(context) {
        override fun notifyDataSetChanged() {
          assertEquals(Looper.getMainLooper(), Looper.myLooper())
          super.notifyDataSetChanged()
        }
      }
    }
    val source = ChartResult.Distribution(
      listOf(AndroidDistribution("Android 16", "16", 36, 0.25, "", emptyList())),
      "2026-09-20"
    )
    chart.showBarData(source)
    instrumentation.runOnMainSync {
      val dataSet = chart.data!!.getDataSetByIndex(0)!!
      val entry = dataSet.getEntryForIndex(0)
      assertEquals(0.25f, entry.y, 0f)
      val expected = java.text.DecimalFormat("###,###,##0.00%").format(0.25)
      assertEquals(expected, dataSet.valueFormatter.getFormattedValue(entry.y, entry, 0, chart.viewPortHandler))
      assertEquals(expected, chart.axisLeft.valueFormatter.getFormattedValue(entry.y, chart.axisLeft))
      assertEquals("0", chart.axisRight.valueFormatter.getFormattedValue(0f, chart.axisRight))
    }
  }

  @Test
  fun detailedAbiSortsBarsAndRetainsEveryMatchingApp() = runBlocking {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme)
    lateinit var bar: BarChart
    instrumentation.runOnMainSync {
      bar = BarChart(context)
    }
    val first = LCItem("first", "First", "", 0, 0, 0, false, 0, 0, 0, 0)
    val second = first.copy(packageName = "second")

    fun installed(item: LCItem, vararg abis: String): PackageInfo {
      val apk = temporary.newFile("${item.packageName}.apk")
      ZipOutputStream(apk.outputStream()).use { zip ->
        for (abi in abis) {
          zip.putNextEntry(ZipEntry("lib/$abi/libtest.so"))
          zip.write(1)
          zip.closeEntry()
        }
      }
      return PackageInfo().apply {
        packageName = item.packageName
        applicationInfo = ApplicationInfo().apply { sourceDir = apk.absolutePath }
      }
    }

    // Encounter x86_64 first. The lower x86 key must still own bar zero.
    val inventory = listOf(installed(first, "x86_64"), installed(second, "x86_64", "x86")).associateBy { it.packageName }
    val koin = GlobalContext.get()
    val repository = object : InstalledAppRepository by koin.get<InstalledAppRepository>() {
      override fun getApplicationMap(forceUpdate: Boolean) = inventory
    }
    val presenter = with(koin) { ChartPresenter(AndroidPackageChartSource(repository), get(), get(), get(), get()) }
    val abi = koin.get<BuiltInStatisticCatalogDataSource>().getStatistics().single { it.id == "builtin.abi" }
    val request = createChartRenderRequest(listOf(first, second), abi, useDetailedAbiChart = true, showSystemApps = true)
    val progress = mutableListOf<Int>()
    val source = presenter.compute(AndroidChartLabels(context), request, progress::add) as ChartResult.Bars
    assertEquals(listOf(50), progress)
    assertEquals(listOf(second), source.groups[0].items)
    assertEquals(listOf(first, second), source.groups[1].items)
    val labels = listOf(context.getString(R.string.x86), context.getString(R.string.x86_64))
    assertEquals(labels, source.groups.map { it.label })
    bar.showBarData(source)
    instrumentation.runOnMainSync {
      val entries = bar.data!!.getDataSetByIndex(0)!!
      assertEquals(2, entries.entryCount)
      assertEquals(1f, entries.getEntryForIndex(0).y, 0f)
      assertEquals(2f, entries.getEntryForIndex(1).y, 0f)
      labels.forEachIndexed { index, label ->
        assertEquals(label, bar.xAxis.valueFormatter.getFormattedValue(index.toFloat(), bar.xAxis))
      }
    }
    bar.showBarData(ChartResult.Bars(emptyList()))
    instrumentation.runOnMainSync { assertEquals(0, bar.data!!.entryCount) }
  }

  @Test
  fun preservesSelectionLabelsAndClearsEmptyData() = runBlocking {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme)
    lateinit var pie: PieChart
    instrumentation.runOnMainSync {
      pie = PieChart(context)
    }
    val first = LCItem("first", "First", "", 0, 0, 0, false, 0, 0, 0, 0)
    val second = first.copy(packageName = "second")
    val icon = StatisticIconSpec()
    val chips = mapOf("first" to listOf("Facet A", "Facet B"))
    suspend fun render(data: MatchGroups, labels: Map<String, List<String>> = emptyMap()): ChartResult.Pie {
      val result = AndroidChartLabels(context).matchPie(data, "Matched", "Unmatched", icon = icon, chips = labels)
      pie.showPieData(result)
      return result
    }
    val binary = render(MatchGroups(listOf(first), listOf(second), emptyList()), chips)
    assertEquals(listOf(first), binary.groups[0].items)
    assertEquals(listOf(second), binary.groups[1].items)
    assertEquals(chips, binary.groups[0].itemChips)
    assertTrue(binary.groups[1].itemChips.isEmpty())
    assertFalse(binary.groups[0].isGrayIcon)
    assertTrue(binary.groups[1].isGrayIcon)
    assertEquals(icon, binary.groups[0].statisticIcon)
    instrumentation.runOnMainSync { assertEquals(2, pie.data!!.entryCount) }
    val unknown = render(MatchGroups(listOf(first), emptyList(), listOf(second)))
    assertEquals(listOf(second), unknown.groups[2].items)
    assertEquals(context.getString(R.string.unknown), unknown.groups[2].label)
    instrumentation.runOnMainSync {
      assertEquals(3, pie.data!!.entryCount)
      assertFalse(pie.isDrawEntryLabelsEnabled)
    }
    val empty = render(MatchGroups(emptyList(), emptyList(), emptyList()))
    assertTrue(empty.groups[0].items.isEmpty())
    assertTrue(empty.groups[0].itemChips.isEmpty())
    assertEquals(2, empty.groups.size)
    instrumentation.runOnMainSync { assertTrue(pie.isEmpty) }
  }
}
