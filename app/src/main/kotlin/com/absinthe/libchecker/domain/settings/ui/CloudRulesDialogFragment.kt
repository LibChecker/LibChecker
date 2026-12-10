package com.absinthe.libchecker.domain.settings.ui

import android.os.Bundle
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.rules.CloudRulesUpdatePlan
import com.absinthe.libchecker.domain.settings.model.CloudRulesDialogAction
import com.absinthe.libchecker.domain.settings.model.CloudRulesDialogState
import com.absinthe.libchecker.domain.settings.model.cloudRulesDialogState
import com.absinthe.libchecker.domain.settings.presentation.SettingsViewModel
import com.absinthe.libchecker.ui.base.BaseBottomSheetViewDialogFragment
import com.absinthe.libchecker.utils.extensions.addPaddingTop
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.showToast
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import org.koin.androidx.viewmodel.ext.android.viewModel
import timber.log.Timber

class CloudRulesDialogFragment : BaseBottomSheetViewDialogFragment<CloudRulesDialogView>() {

  private val viewModel: SettingsViewModel by viewModel(ownerProducer = { requireParentFragment() })
  private var versionInfo: CloudRulesUpdatePlan? = null
  private val requests = MutableSharedFlow<CloudRulesUpdatePlan?>(extraBufferCapacity = 1)

  override fun initRootView(): CloudRulesDialogView = CloudRulesDialogView(requireContext())

  override fun init() {
    root.addPaddingTop(16.dp)
    root.bind(CloudRulesDialogState.Loading, ::handleAction)
  }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    viewLifecycleOwner.lifecycleScope.launch {
      viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
        requests.onStart { emit(null) }.collectLatest { submittedPlan ->
          loadVersionInfo(submittedPlan)
        }
      }
    }
  }

  private suspend fun loadVersionInfo(submittedPlan: CloudRulesUpdatePlan?) {
    versionInfo = null
    root.bind(CloudRulesDialogState.Loading, ::handleAction)
    val update = viewModel.awaitRulesUpdate()
    val installed = update?.getOrElseRecoverable { failure ->
      Timber.w(failure)
      context?.showToast(R.string.toast_cloud_rules_update_error)
      null
    }
    // A reopened dialog may use a different source while the previous download finishes.
    versionInfo = if (submittedPlan != null && installed != null) {
      submittedPlan.copy(localVersion = installed)
    } else {
      fetchVersionInfo()
    }
    val state = versionInfo?.let { cloudRulesDialogState(it.localVersion, it.remoteVersion) }
      ?: CloudRulesDialogState.Error(
        runCatching { viewModel.getCloudRulesLocalVersion() }.getOrElseRecoverable { e ->
          Timber.w(e)
          null
        }
      )
    root.bind(state, ::handleAction)
  }

  private suspend fun fetchVersionInfo(): CloudRulesUpdatePlan? {
    return runCatching {
      viewModel.getCloudRulesVersionInfo()
    }.getOrElseRecoverable { e ->
      Timber.w(e)
      null
    }
  }

  private fun handleAction(action: CloudRulesDialogAction) {
    when (action) {
      CloudRulesDialogAction.Retry -> requests.tryEmit(null)

      CloudRulesDialogAction.Update -> {
        val plan = versionInfo ?: return
        viewModel.updateCloudRules(plan)
        requests.tryEmit(plan)
      }
    }
  }
}
