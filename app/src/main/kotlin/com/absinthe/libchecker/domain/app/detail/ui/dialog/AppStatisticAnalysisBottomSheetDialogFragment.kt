package com.absinthe.libchecker.domain.app.detail.ui.dialog

import android.content.DialogInterface
import android.os.Bundle
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.domain.app.detail.statistics.AppStatisticAnalysisState
import com.absinthe.libchecker.domain.app.detail.ui.view.AppStatisticAnalysisBottomSheetView
import com.absinthe.libchecker.domain.statistics.chart.usecase.ResolveStatisticIconFileUseCase
import com.absinthe.libchecker.ui.base.BaseBottomSheetViewDialogFragment
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.activityViewModel

class AppStatisticAnalysisBottomSheetDialogFragment : BaseBottomSheetViewDialogFragment<AppStatisticAnalysisBottomSheetView>() {

  private val viewModel: DetailViewModel by activityViewModel()
  private val resolveStatisticIconFile: ResolveStatisticIconFileUseCase by inject()
  private var awaitingPackage: Job? = null
  private var owner: Long? = null

  override fun initRootView(): AppStatisticAnalysisBottomSheetView {
    return AppStatisticAnalysisBottomSheetView(
      context = requireContext(),
      onAnalysisClick = { analysis ->
        AppStatisticRuleDetailsDialog.show(
          requireContext(),
          analysis,
          viewLifecycleOwner.lifecycleScope,
          resolveStatisticIconFile
        )
      }
    )
  }

  override fun init() {
    maxPeekHeightPercentage = 0.75f
    root.bind(AppStatisticAnalysisState.Loading(0))
  }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    viewLifecycleOwner.lifecycleScope.launch {
      viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
        viewModel.appStatisticAnalysisState.collect(root::bind)
      }
    }
    awaitingPackage = viewLifecycleOwner.lifecycleScope.launch {
      viewModel.packageInfoStateFlow.filterNotNull().first()
      owner = viewModel.analysisId
      viewModel.analyzeOnlineStatistics()
    }
  }

  override fun onDismiss(dialog: DialogInterface) {
    awaitingPackage?.cancel()
    awaitingPackage = null
    if (owner == viewModel.analysisId) viewModel.cancelOnlineStatisticAnalysis()
    owner = null
    super.onDismiss(dialog)
  }
}
