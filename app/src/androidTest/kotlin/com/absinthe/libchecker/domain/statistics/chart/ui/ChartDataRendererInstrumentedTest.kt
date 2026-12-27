package com.absinthe.libchecker.domain.statistics.chart.ui

import android.os.Looper
import android.view.MenuItem
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.R
import com.absinthe.libchecker.data.statistics.BuiltInStatisticCatalogDataSource
import com.absinthe.libchecker.domain.statistics.chart.model.LOADING_PROGRESS_MAX
import com.absinthe.libchecker.domain.statistics.chart.presentation.ChartViewModel
import com.absinthe.libchecker.domain.statistics.chart.repository.StatisticCatalogRepository
import com.github.mikephil.charting.charts.PieChart
import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class ChartDataRendererInstrumentedTest {

  @Test
  fun rebuildingTheToolbarKeepsDetailSwitchOffUnsupportedCharts(): Unit = runBlocking {
    val koin = GlobalContext.get()
    val original = koin.get<StatisticCatalogRepository>()
    val builtIns = koin.get<BuiltInStatisticCatalogDataSource>().getStatistics().associateBy { it.id }
    val selection = listOf(builtIns.getValue("builtin.abi"), builtIns.getValue("builtin.target-sdk"))
    val catalog = object : StatisticCatalogRepository by original {
      override suspend fun getSelectedStatistics() = selection
    }
    try {
      koin.declare<StatisticCatalogRepository>(catalog)
      ActivityScenario.launch(ChartActivity::class.java).use { scenario ->
        lateinit var model: ChartViewModel
        scenario.onActivity {
          model = it.supportFragmentManager.fragments.filterIsInstance<ChartFragment>().single().viewModel
        }
        withTimeout(15_000) {
          model.statisticSelectorPlan.first { it.visibleStatistics == selection }
        }
        lateinit var previous: MenuItem
        scenario.onActivity {
          model.selectStatistic("builtin.target-sdk")
          previous = checkNotNull(it.binding.toolbar.menu.findItem(R.id.action_switch))
          it.invalidateOptionsMenu()
        }
        withTimeout(5_000) {
          var replaced = false
          while (!replaced) {
            scenario.onActivity {
              val item = it.binding.toolbar.menu.findItem(R.id.action_switch)
              replaced = item != null && item !== previous
            }
            if (!replaced) delay(16)
          }
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        scenario.onActivity {
          assertFalse(model.detailAbiSwitchVisibility.value)
          assertFalse(it.binding.toolbar.menu.findItem(R.id.action_switch).actionView!!.isShown)
          model.selectStatistic("builtin.abi")
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        scenario.onActivity {
          assertTrue(it.binding.toolbar.menu.findItem(R.id.action_switch).actionView!!.isShown)
        }
      }
    } finally {
      koin.declare(original)
    }
  }

  @Test
  fun emptyResultFinishesLoadingEvenWithoutSourceProgress() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val committed = CompletableDeferred<Unit>()
    val events = mutableListOf<String>()
    try {
      withContext(Dispatchers.Main) {
        val chartHost = FrameLayout(context)
        val chart = PieChart(context)
        val renderer = ChartDataRenderer(scope, chartHost) { progress ->
          events += "progress:$progress"
          if (progress == LOADING_PROGRESS_MAX) committed.complete(Unit)
        }
        renderer.showInitialChart(chart)
        assertTrue(chart.isLoading)
        renderer.render(
          prepare = { withContext(Dispatchers.Main) { PieChart(context) } to Unit },
          commitChart = { chart },
          onCommitted = { committedChart, _ ->
            assertSame(chart, committedChart)
            assertSame(chart, chartHost.getChildAt(0))
            assertEquals(1, chartHost.childCount)
            assertFalse(chart.isLoading)
            assertTrue(chart.isEmpty)
            events += "committed"
          }
        )
      }
      withTimeout(5_000) { committed.await() }
      assertEquals(listOf("committed", "progress:$LOADING_PROGRESS_MAX"), events)
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun terminalProgressIsReportedAfterChartCommit() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val terminalProgressReported = CompletableDeferred<Unit>()
    val events = Collections.synchronizedList(mutableListOf<String>())

    withContext(Dispatchers.Main) {
      val chartHost = FrameLayout(context)
      val renderer = ChartDataRenderer(scope, chartHost) { progress ->
        events += "progress:$progress"
        if (progress == LOADING_PROGRESS_MAX) {
          terminalProgressReported.complete(Unit)
        }
      }
      renderer.render(
        prepare = { onProgress ->
          onProgress(LOADING_PROGRESS_MAX)
          withContext(Dispatchers.Main) { View(context) } to Unit
        },
        onCommitted = { _, _ -> events += "committed" }
      )
    }

    terminalProgressReported.await()
    assertEquals(
      listOf("committed", "progress:$LOADING_PROGRESS_MAX"),
      events
    )
    scope.cancel()
  }

  @Test
  fun latestRenderWaitsForPreviousComputationAndAtomicallyOwnsChartHost() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val firstRenderStarted = CompletableDeferred<Unit>()
    val releaseFirstRender = CompletableDeferred<Unit>()
    val latestRenderStarted = CompletableDeferred<Unit>()
    val latestRenderCommitted = CompletableDeferred<Unit>()
    val reportedProgress = Collections.synchronizedList(mutableListOf<Int>())
    lateinit var chartHost: FrameLayout
    lateinit var initialChart: View
    lateinit var staleChart: View
    lateinit var latestChart: View
    lateinit var renderer: ChartDataRenderer

    withContext(Dispatchers.Main) {
      chartHost = FrameLayout(context)
      initialChart = View(context)
      staleChart = View(context)
      latestChart = View(context)
      renderer = ChartDataRenderer(scope, chartHost) {
        assertEquals(Looper.getMainLooper(), Looper.myLooper())
        reportedProgress += it
      }
      renderer.showInitialChart(initialChart)
      renderer.render(
        prepare = { onProgress ->
          firstRenderStarted.complete(Unit)
          withContext(NonCancellable) {
            releaseFirstRender.await()
            onProgress(STALE_PROGRESS)
          }
          staleChart to "stale"
        },
        onCommitted = { _, _ -> error("Stale chart committed") }
      )
    }

    firstRenderStarted.await()
    withContext(Dispatchers.Main) {
      assertSame(initialChart, chartHost.getChildAt(0))
      renderer.render(
        prepare = { onProgress ->
          latestRenderStarted.complete(Unit)
          onProgress(LATEST_PROGRESS)
          latestChart to "latest"
        },
        onCommitted = { _, result ->
          assertEquals("latest", result)
          latestRenderCommitted.complete(Unit)
        }
      )
    }

    delay(STALE_RENDER_SETTLE_MILLIS)
    assertFalse(latestRenderStarted.isCompleted)
    releaseFirstRender.complete(Unit)
    withTimeout(5_000) { latestRenderCommitted.await() }
    delay(STALE_RENDER_SETTLE_MILLIS)

    withContext(Dispatchers.Main) {
      assertEquals(1, chartHost.childCount)
      assertSame(latestChart, chartHost.getChildAt(0))
    }
    assertTrue(LATEST_PROGRESS in reportedProgress)
    assertTrue(STALE_PROGRESS !in reportedProgress)
    scope.cancel()
  }

  private companion object {
    const val LATEST_PROGRESS = 20
    const val STALE_PROGRESS = 90
    const val STALE_RENDER_SETTLE_MILLIS = 100L
  }
}
