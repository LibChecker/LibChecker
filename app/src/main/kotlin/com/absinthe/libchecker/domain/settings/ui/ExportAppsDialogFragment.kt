package com.absinthe.libchecker.domain.settings.ui

import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.absinthe.libchecker.domain.settings.model.ExportAppsDialogState
import com.absinthe.libchecker.domain.settings.presentation.ExportAppsViewModel
import com.absinthe.libchecker.domain.settings.presentation.SettingsViewModel
import com.absinthe.libchecker.ui.base.BaseBottomSheetViewDialogFragment
import com.absinthe.libchecker.utils.extensions.launchDocument
import kotlinx.coroutines.launch
import org.koin.androidx.viewmodel.ext.android.viewModel

class ExportAppsDialogFragment : BaseBottomSheetViewDialogFragment<ExportAppsDialogView>() {

  private val viewModel: SettingsViewModel by viewModel(ownerProducer = { requireParentFragment() })
  private val export: ExportAppsViewModel by viewModel()
  private val createDocumentLauncher =
    registerForActivityResult(ActivityResultContracts.CreateDocument(MIME_TYPE_LCAPPS)) { uri -> export.destination(uri) }

  override fun initRootView(): ExportAppsDialogView = ExportAppsDialogView(requireContext())

  override fun init() = Unit

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    viewLifecycleOwner.lifecycleScope.launch {
      viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
        export.state.collect { state ->
          isCancelable = state is ExportAppsDialogState.Done || state is ExportAppsDialogState.Incomplete || state == ExportAppsDialogState.Ready
          root.bind(state) { handleAction() }
        }
      }
    }
  }

  private fun handleAction() {
    when (export.state.value) {
      ExportAppsDialogState.Ready, is ExportAppsDialogState.Incomplete -> {
        export.choosing()
        if (!createDocumentLauncher.launchDocument(requireContext(), viewModel.buildInstalledAppsExportFileName())) {
          export.destination(null)
        }
      }

      is ExportAppsDialogState.Done -> dismissAllowingStateLoss()

      is ExportAppsDialogState.Exporting -> export.cancel()

      ExportAppsDialogState.Preparing, ExportAppsDialogState.Cancelling -> Unit
    }
  }

  private companion object {
    const val MIME_TYPE_LCAPPS = "application/octet-stream"
  }
}
