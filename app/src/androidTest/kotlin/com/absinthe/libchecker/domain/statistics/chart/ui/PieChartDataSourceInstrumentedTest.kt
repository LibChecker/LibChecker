package com.absinthe.libchecker.domain.statistics.chart.ui

import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.graphics.toColorInt
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.R
import com.absinthe.libchecker.data.statistics.BuiltInStatisticCatalogDataSource
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.feature.CURRENT_FEATURE_SCAN
import com.absinthe.libchecker.domain.app.feature.Features
import com.absinthe.libchecker.domain.statistics.chart.model.ChartResult
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticCalculationKind
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticCalculationSpec
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticComparisonOperator
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticConditionSpec
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticEvidence
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticFacetSpec
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticFacetsSpec
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticPredicateValue
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticTitleSpec
import com.absinthe.libchecker.domain.statistics.chart.presentation.ChartPresenter
import com.absinthe.libchecker.domain.statistics.chart.presentation.alignmentPie
import com.absinthe.libchecker.domain.statistics.chart.presentation.createChartRenderRequest
import com.absinthe.libchecker.domain.statistics.chart.source.showPieData
import com.absinthe.libchecker.domain.statistics.chart.usecase.PageSize16KBChartData
import com.github.mikephil.charting.charts.PieChart
import com.github.mikephil.charting.formatter.PercentFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class PieChartDataSourceInstrumentedTest {
  @Test
  fun featureChartsKeepFilteredGroupsLabelsColorsAndSelectionTargets() = runBlocking {
    val cases = listOf(
      Triple(Features.KOTLIN_USED, R.string.string_kotlin_used, "#7E52FF" to "#D9318E"),
      Triple(Features.JETPACK_COMPOSE, R.string.string_compose_used, "#37bf6e" to "#073042"),
      Triple(Features.SPLIT_APKS, R.string.app_bundle, "#4285f4" to "#3ddc84")
    )
    for ((kind, label, colors) in cases) {
      val matched = item("matched", kind)
      val unmatched = item("unmatched", CURRENT_FEATURE_SCAN)
      val items = listOf(matched, unmatched, matched.copy(packageName = "system", isSystem = true))
      val chart = newChart()
      val id = when (kind) {
        Features.KOTLIN_USED -> "builtin.kotlin"
        Features.JETPACK_COMPOSE -> "builtin.jetpack-compose"
        else -> "builtin.app-bundle"
      }
      val source = chart.render(id, items)
      assertEquals(listOf(matched), source.groups[0].items)
      assertEquals(listOf(unmatched), source.groups[1].items)
      assertEquals(2, source.groups.size)
      assertFalse(source.groups[0].isGrayIcon)
      assertTrue(source.groups[1].isGrayIcon)
      withContext(Dispatchers.Main) {
        val data = requireNotNull(chart.data!!.dataSet)
        assertEquals(2, data.entryCount)
        assertEquals(chart.context.getString(label), data.getEntryForIndex(0).label)
        assertEquals(1f, data.getEntryForIndex(0).y, 0f)
        assertEquals(1f, data.getEntryForIndex(1).y, 0f)
        assertEquals(listOf(colors.first.toColorInt(), colors.second.toColorInt()), data.colors)
        assertTrue(data.valueFormatter is PercentFormatter)
      }
    }
  }

  @Test
  fun unknownAppsHaveASeparateSelectableSlice() = runBlocking {
    val items = listOf(item("yes", Features.SPLIT_APKS), item("no", CURRENT_FEATURE_SCAN), item("pending", -1))
    val chart = newChart()
    val source = chart.render("builtin.app-bundle", items)
    assertEquals(listOf(items.last()), source.groups[2].items)
    withContext(Dispatchers.Main) {
      val data = requireNotNull(chart.data!!.dataSet)
      assertEquals(3, data.entryCount)
      assertEquals(chart.context.getString(R.string.unknown), data.getEntryForIndex(2).label)
      assertEquals(1f, data.getEntryForIndex(2).y, 0f)
    }
  }

  @Test
  fun alignmentKeepsAllThreeSelectionIndices() = runBlocking {
    val supported = item("supported", 0)
    val chart = newChart()
    val source = AndroidChartLabels(chart.context).alignmentPie(PageSize16KBChartData(listOf(supported), emptyList(), emptyList()))
    chart.showPieData(source)
    assertEquals(listOf(supported), source.groups[0].items)
    withContext(Dispatchers.Main) {
      val data = requireNotNull(chart.data!!.dataSet)
      assertEquals(3, data.entryCount)
      assertEquals(0f, data.getEntryForIndex(2).y, 0f)
    }
  }

  @Test
  fun noMatchingAppsProducesTheNativeEmptyStateInsteadOfAnAllZeroPie() = runBlocking {
    val systemApp = item("system", Features.KOTLIN_USED).copy(isSystem = true)
    val chart = newChart()
    val source = chart.render("builtin.kotlin", listOf(systemApp))
    withContext(Dispatchers.Main) {
      assertTrue(chart.isEmpty)
      assertEquals(0, chart.data!!.entryCount)
    }
    assertTrue(source.groups[0].items.isEmpty())
    assertTrue(source.groups[1].items.isEmpty())
  }

  @Test
  fun abiLegendAndDetailTitleCanDifferWithoutChangingSelection() = runBlocking {
    val chart = newChart()
    val app = item("arm64", 0)
    val source = chart.render("builtin.abi", listOf(app))
    val label = chart.context.getString(R.string.string_64_bit)
    assertEquals(label, source.groups[0].legend)
    assertEquals(chart.context.getString(R.string.title_statistics_dialog, label), source.groups[0].label)
    assertEquals(listOf(app), source.groups[0].items)
    assertEquals(3, source.groups.size)
  }

  @Test
  fun facetsUseTranslatedShortTitlesAndKeepOnlyMatchingChips() = runBlocking {
    val chart = newChart()
    val koin = GlobalContext.get()
    val template = koin.get<BuiltInStatisticCatalogDataSource>().getStatistics().first()
    fun title(value: String) = StatisticTitleSpec(translations = mapOf("en" to value))
    fun facet(id: String, minimum: Long) = StatisticFacetSpec(
      id,
      title("Full $id"),
      title(id),
      StatisticConditionSpec(
        evidence = StatisticEvidence.TARGET_SDK,
        operator = StatisticComparisonOperator.GREATER_THAN_OR_EQUAL,
        value = StatisticPredicateValue(integer = minimum)
      )
    )
    val facets = StatisticFacetsSpec(title("Modern"), title("Legacy"), listOf(facet("A", 34), facet("B", 35)))
    val statistic = template.copy(calculation = StatisticCalculationSpec(StatisticCalculationKind.FACETS, facets = facets))
    val items = listOf(item("recent", 0), item("old", 0).copy(targetApi = 33))
    val progress = mutableListOf<Int>()
    val request = createChartRenderRequest(items, statistic, false, true)
    val result = koin.get<ChartPresenter>().compute(AndroidChartLabels(chart.context), request, progress::add) as ChartResult.Pie
    assertEquals(listOf(49, 99), progress)
    assertEquals(listOf(items.first()), result.groups.first().items)
    assertEquals(mapOf("recent" to listOf("A", "B")), result.groups.first().itemChips)
    assertEquals(listOf(items.last()), result.groups.last().items)
    assertTrue(result.groups.last().itemChips.isEmpty())
    assertFalse(result.drawEntryLabels)
  }

  private suspend fun PieChart.render(id: String, items: List<LCItem>): ChartResult.Pie {
    val koin = GlobalContext.get()
    val statistic = koin.get<BuiltInStatisticCatalogDataSource>().getStatistics().single { it.id == id }
    val request = createChartRenderRequest(items, statistic, useDetailedAbiChart = false, showSystemApps = false)
    val result = koin.get<ChartPresenter>().compute(AndroidChartLabels(context), request) { error("Unexpected progress") } as ChartResult.Pie
    showPieData(result)
    return result
  }

  private suspend fun newChart(): PieChart = withContext(Dispatchers.Main) {
    PieChart(ContextThemeWrapper(InstrumentationRegistry.getInstrumentation().targetContext, R.style.AppTheme))
  }

  private fun item(name: String, features: Int) = LCItem(name, name, "1", 1, 0, 0, false, 0, features, 35, 0)
}
