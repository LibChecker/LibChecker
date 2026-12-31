package com.absinthe.libchecker.domain.statistics.chart.ui

import android.graphics.Color
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import coil3.load
import coil3.request.transformations
import com.absinthe.libchecker.R
import com.absinthe.libchecker.api.ApiUrls
import com.absinthe.libchecker.constant.AndroidVersions
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.databinding.FragmentPieChartBinding
import com.absinthe.libchecker.domain.statistics.chart.model.ChartResult
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticDashboard
import com.absinthe.libchecker.domain.statistics.chart.presentation.ChartProgressPlan
import com.absinthe.libchecker.domain.statistics.chart.presentation.ChartRenderRequest
import com.absinthe.libchecker.domain.statistics.chart.presentation.ChartRenderRequestKey
import com.absinthe.libchecker.domain.statistics.chart.presentation.ChartViewModel
import com.absinthe.libchecker.domain.statistics.chart.presentation.initialProgress
import com.absinthe.libchecker.domain.statistics.chart.source.IntegerFormatter
import com.absinthe.libchecker.domain.statistics.chart.source.showBarData
import com.absinthe.libchecker.domain.statistics.chart.source.showPieData
import com.absinthe.libchecker.domain.statistics.chart.ui.view.AsymmetricBarChartRenderer
import com.absinthe.libchecker.domain.statistics.chart.ui.view.ChartDetailItemView
import com.absinthe.libchecker.domain.statistics.chart.ui.view.MarketDistributionDashboardView
import com.absinthe.libchecker.ui.base.BaseFragment
import com.absinthe.libchecker.ui.base.SaturationTransformation
import com.absinthe.libchecker.ui.statistics.loadStatisticIcon
import com.absinthe.libchecker.ui.statistics.resolve
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.Telemetry
import com.absinthe.libchecker.utils.extensions.applySystemBarsPadding
import com.absinthe.libchecker.utils.extensions.copyToClipboard
import com.absinthe.libchecker.utils.extensions.fullWidthParams
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.matchParentParams
import com.github.mikephil.charting.charts.BarChart
import com.github.mikephil.charting.charts.Chart
import com.github.mikephil.charting.charts.HorizontalBarChart
import com.github.mikephil.charting.charts.PieChart
import com.github.mikephil.charting.components.Legend
import com.github.mikephil.charting.components.XAxis
import com.github.mikephil.charting.data.Entry
import com.github.mikephil.charting.highlight.Highlight
import com.github.mikephil.charting.listener.OnChartValueSelectedListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.androidx.viewmodel.ext.android.activityViewModel
import timber.log.Timber

class ChartFragment :
  BaseFragment<FragmentPieChartBinding>(),
  OnChartValueSelectedListener {

  override fun inflateBinding(inflater: LayoutInflater) = FragmentPieChartBinding.inflate(inflater)

  internal val viewModel: ChartViewModel by activityViewModel()
  private lateinit var chartView: Chart<*>
  private var result: ChartResult? = null
  private var chartTitle: String? = null
  private var dialog: ClassifyBottomSheetDialogFragment? = null
  private var showClassifyDialogJob: Job? = null
  private lateinit var chartDataRenderer: ChartDataRenderer
  private lateinit var statisticSelectorController: StatisticSelectorController
  private lateinit var dashboardVisibilityController: DashboardVisibilityController
  private var currentChartRequestKey: ChartRenderRequestKey? = null
  internal val renderedStatisticId
    get() = committedChartRequestKey?.takeIf { it == currentChartRequestKey }?.statisticKey?.substringBeforeLast('@')
  private var committedChartRequestKey: ChartRenderRequestKey? = null
  private var currentProgressPlan: ChartProgressPlan? = null

  override fun init() {
    binding.root.applySystemBarsPadding(top = true, bottom = true)
    chartDataRenderer = ChartDataRenderer(
      scope = viewLifecycleOwner.lifecycleScope,
      chartHost = binding.chartHost,
      onLoadingProgressChanged = viewModel::setLoadingProgress
    )
    statisticSelectorController = StatisticSelectorController(
      context = requireContext(),
      container = binding.featuresContainer,
      chartContainer = binding.chartContainer,
      onStatisticSelected = viewModel::selectStatistic,
      onAddStatistic = {
        StatisticCatalogEditorBottomSheetDialogFragment().show(
          childFragmentManager,
          StatisticCatalogEditorBottomSheetDialogFragment::class.java.name
        )
      }
    )
    dashboardVisibilityController = DashboardVisibilityController(
      dashboard = binding.dashboardContainer,
      content = binding.animatedContentContainer
    )

    chartView = generatePieChartView()
    committedChartRequestKey = null
    chartDataRenderer.showInitialChart(chartView)
    updateProgressIndicator()

    lifecycleScope.launch {
      lifecycle.repeatOnLifecycle(Lifecycle.State.CREATED) {
        viewModel.statisticSelectorPlan.collect(statisticSelectorController::render)
      }
    }
    lifecycleScope.launch {
      lifecycle.repeatOnLifecycle(Lifecycle.State.CREATED) {
        viewModel.chartRenderRequests.collect(::renderChart)
      }
    }
    lifecycleScope.launch {
      lifecycle.repeatOnLifecycle(Lifecycle.State.CREATED) {
        viewModel.loadingProgress.collect { updateProgressIndicator() }
      }
    }
    lifecycleScope.launch {
      lifecycle.repeatOnLifecycle(Lifecycle.State.CREATED) {
        viewModel.distributionLastUpdateTime.collect { time ->
          (binding.dashboardContainer.getChildAt(0) as? MarketDistributionDashboardView)?.let {
            it.subtitle.text = getDistDashboardSubtitle(time)
          }
        }
      }
    }
  }

  override fun onDestroyView() {
    result = null
    chartView.stopAnimations()
    dashboardVisibilityController.cancel()
    super.onDestroyView()
  }

  private fun updateProgressIndicator() {
    val progressPlan = viewModel.createProgressPlan()
    val previousPlan = currentProgressPlan
    currentProgressPlan = progressPlan

    dashboardVisibilityController.setVisible(
      visible = !progressPlan.isVisible,
      animate = previousPlan != null
    )
    binding.loadingContainer.isVisible = progressPlan.isVisible
    binding.progressIndicator.let { indicator ->
      if (!progressPlan.isVisible) return@let

      if (previousPlan?.isIndeterminate != progressPlan.isIndeterminate) {
        indicator.isIndeterminate = progressPlan.isIndeterminate
      }
      if (progressPlan.isIndeterminate) {
        if (indicator.progress != 0) {
          indicator.progress = 0
        }
      } else if (
        previousPlan?.progress != progressPlan.progress ||
        previousPlan.isIndeterminateOrHidden()
      ) {
        indicator.setProgressCompat(
          progressPlan.progress,
          previousPlan?.isVisible == true
        )
      }
    }
  }

  private fun renderChart(request: ChartRenderRequest) {
    val context = context ?: return
    val reset = currentChartRequestKey?.canContinueLoadingProgress(request.key) != true || !viewModel.isChartLoading
    currentChartRequestKey = request.key
    viewModel.setLoadingProgress(request.initialProgress, allowDecrease = reset)
    chartDataRenderer.render(
      prepare = { progress ->
        val data = viewModel.charts.compute(AndroidChartLabels(context), request, progress)
        val prepared: Chart<*> = when (data) {
          is ChartResult.Pie -> withContext(Dispatchers.Main) { generatePieChartView() }.apply { showPieData(data) }
          is ChartResult.Bar -> withContext(Dispatchers.Main) { generateBarChartView() }.apply { showBarData(data) }
        }
        prepared to data
      },
      commitChart = { prepared ->
        val current = chartView
        when {
          committedChartRequestKey?.statisticKey != request.key.statisticKey -> prepared
          current is PieChart && prepared is PieChart -> current.apply { updateFrom(prepared) }
          current is BarChart && prepared is BarChart -> current.apply { updateFrom(prepared) }
          else -> prepared
        }
      }
    ) { chart, data ->
      if (chartView !== chart) chart.animateEntrance()
      chartView = chart
      committedChartRequestKey = request.key
      result = data
      chartTitle = request.statistic.title.resolve(context)
      if (data is ChartResult.Distribution) viewModel.setDistributionLastUpdateTime(data.lastUpdateTime)
      applyDashboardView(data, request.statistic.dashboard)
    }
    Telemetry.recordEvent(
      Constants.Event.CHART,
      mapOf(Telemetry.Param.ITEM_ID to request.statistic.id)
    )
  }

  override fun onNothingSelected() {
    Timber.d("Nothing selected")
  }

  override fun onValueSelected(e: Entry<*>, h: Highlight) {
    if (dialog != null || showClassifyDialogJob?.isActive == true) return
    if (result is ChartResult.Distribution) {
      chartView.highlightValue(null)
      return
    }

    applyItemSelect(h.x.toInt())
  }

  private fun generatePieChartView(): PieChart {
    val colorOnSurface =
      requireContext().getColorByAttr(com.google.android.material.R.attr.colorOnSurface)
    return PieChart(requireContext()).apply {
      layoutParams = matchParentParams(FrameLayout::LayoutParams)
      dragDecelerationFrictionCoef = 0.95f
      description.isEnabled = false
      legend.apply {
        verticalAlignment = Legend.LegendVerticalAlignment.BOTTOM
        horizontalAlignment = Legend.LegendHorizontalAlignment.LEFT
        orientation = Legend.LegendOrientation.HORIZONTAL
        textColor = colorOnSurface
        xEntrySpace = 7f
        yEntrySpace = 0f
        isWordWrapEnabled = true
      }
      isUsePercentValuesEnabled = true
      setExtraOffsets(32f, 0f, 32f, 0f)
      entryLabelColor = colorOnSurface
      entryLabelTextSize = 11f
      configureEmptyState()
      onChartValueSelectedListener = this@ChartFragment
      holeColor = Color.TRANSPARENT
    }
  }

  private fun generateBarChartView(): HorizontalBarChart {
    val colorOnSurface =
      requireContext().getColorByAttr(com.google.android.material.R.attr.colorOnSurface)
    return HorizontalBarChart(requireContext()).apply {
      renderer = AsymmetricBarChartRenderer(this)
      layoutParams = matchParentParams(FrameLayout::LayoutParams)
      description.isEnabled = false
      legend.isEnabled = false
      isDragEnabled = true
      isDrawBordersEnabled = false
      isDrawGridBackgroundEnabled = false
      isFitBarsEnabled = true
      xAxis.apply {
        position = XAxis.XAxisPosition.BOTTOM
        isDrawGridLinesEnabled = false
        granularity = 1f
        textSize = 10f
        textColor = colorOnSurface
        isDrawLabelsEnabled = true
      }
      axisLeft.apply {
        valueFormatter = IntegerFormatter()
        isDrawGridLinesEnabled = false
        isDrawZeroLineEnabled = false
        textColor = colorOnSurface
      }
      axisRight.apply {
        valueFormatter = IntegerFormatter()
        isDrawGridLinesEnabled = false
        isDrawZeroLineEnabled = false
        textColor = colorOnSurface
      }
      maxVisibleCount = 50
      isDrawGridBackgroundEnabled = false
      isDrawBordersEnabled = false
      isDrawMarkersEnabled = false
      setExtraOffsets(12f, 0f, 24f, 0f)
      configureEmptyState()
      onChartValueSelectedListener = this@ChartFragment
    }
  }

  private fun Chart<*>.configureEmptyState() {
    val color = context.getColorByAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
    noDataText = getString(R.string.chart_no_data)
    loadingText = getString(R.string.loading)
    noDataTextColor = color
    noDataIconColor = ColorUtils.setAlphaComponent(color, 84)
  }

  private fun applyDashboardView(data: ChartResult, dashboard: StatisticDashboard) {
    binding.dashboardContainer.removeAllViews()
    if (dashboard == StatisticDashboard.ANDROID_DISTRIBUTION) {
      val view = MarketDistributionDashboardView(requireContext()).apply {
        layoutParams = fullWidthParams(ViewGroup::LayoutParams)
        chip.setOnClickListener {
          context.copyToClipboard(ApiUrls.ANDROID_VERSION_DISTRIBUTION_URL)
        }
        if (viewModel.distributionLastUpdateTime.value.isNotEmpty()) {
          subtitle.text = getDistDashboardSubtitle(viewModel.distributionLastUpdateTime.value)
        }
        updateContentDescription()
      }
      binding.dashboardContainer.addView(view)
    } else if (data is ChartResult.Pie) {
      data.groups.forEachIndexed { key, value ->
        val view = ChartDetailItemView(requireContext()).apply {
          layoutParams = fullWidthParams(ViewGroup::LayoutParams)
          container.apply {
            val statisticIcon = value.statisticIcon
            if (statisticIcon != null) {
              icon.loadStatisticIcon(
                icon = statisticIcon,
                selected = false,
                grayscale = value.isGrayIcon
              )
            } else {
              icon.load(value.iconRes) {
                if (value.isGrayIcon) {
                  transformations(SaturationTransformation(0f))
                }
              }
            }
            labelName.text = value.label
            // noinspection SetTextI18n
            count.text = value.items.size.toString()
            setOnClickListener {
              if (value.items.isNotEmpty()) {
                applyItemSelect(key)
              }
            }
          }
        }
        binding.dashboardContainer.addView(view)
      }
    }
  }

  private fun applyItemSelect(x: Int) {
    if (OsUtils.atLeastR()) {
      chartView.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
    }

    val group = result?.groups?.getOrNull(x) ?: return
    val title = if (group.apiLevel == null) chartTitle ?: group.label else group.label
    val subtitle = group.label.takeIf { group.apiLevel == null }
    showClassifyDialogJob = viewLifecycleOwner.lifecycleScope.launch {
      val state = viewModel.buildClassifyDialogState(group, title, subtitle)
      val hostActivity = activity
      if (!isAdded || hostActivity == null || dialog != null) {
        return@launch
      }

      viewModel.classifyDialogState = state
      dialog = ClassifyBottomSheetDialogFragment().also {
        it.setOnDismiss {
          this@ChartFragment.dialog = null
          chartView.highlightValue(null)
        }
        it.show(
          hostActivity.supportFragmentManager,
          ClassifyBottomSheetDialogFragment::class.java.name
        )
      }
    }
  }

  private fun getDistDashboardSubtitle(time: String): String {
    var androidVersion = AndroidVersions.simpleVersions[Build.VERSION.SDK_INT] ?: Build.VERSION.RELEASE
    if (OsUtils.atLeastBaklava()) {
      val minor = Build.getMinorSdkVersion(Build.VERSION.SDK_INT_FULL)
      if (minor > 0) {
        androidVersion = androidVersion.plus(", minor $minor")
      }
    }
    return getString(R.string.android_dist_subtitle_format, time) + System.lineSeparator() + "API ${Build.VERSION.SDK_INT} (Android $androidVersion)"
  }
}

private fun ChartProgressPlan?.isIndeterminateOrHidden(): Boolean {
  return this == null || !isVisible || isIndeterminate
}
