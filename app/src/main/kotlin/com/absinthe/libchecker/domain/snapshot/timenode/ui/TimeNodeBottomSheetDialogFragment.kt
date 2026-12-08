package com.absinthe.libchecker.domain.snapshot.timenode.ui

import android.graphics.Rect
import android.view.ContextThemeWrapper
import androidx.appcompat.app.AlertDialog
import androidx.core.os.bundleOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.absinthe.libchecker.R
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.snapshot.detail.ui.launchSnapshotDetail
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDropTarget
import com.absinthe.libchecker.domain.snapshot.timenode.model.DayContribution
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotUpdatedAppItem
import com.absinthe.libchecker.domain.snapshot.timenode.model.TimeNodeBottomSheetAction
import com.absinthe.libchecker.domain.snapshot.timenode.model.TimeNodeBottomSheetState
import com.absinthe.libchecker.domain.snapshot.timenode.model.TimeNodeHeaderState
import com.absinthe.libchecker.domain.snapshot.timenode.presentation.TimeNodeViewModel
import com.absinthe.libchecker.domain.snapshot.timenode.ui.view.SnapshotContributionUpdatesPopup
import com.absinthe.libchecker.domain.snapshot.timenode.ui.view.TimeNodeBottomSheetView
import com.absinthe.libchecker.ui.base.BaseAlertDialogBuilder
import com.absinthe.libchecker.ui.base.BaseBottomSheetViewDialogFragment
import com.absinthe.libchecker.utils.Telemetry
import com.absinthe.libchecker.utils.Toasty
import com.absinthe.libchecker.utils.UiUtils
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.extensions.putArguments
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koin.androidx.viewmodel.ext.android.viewModel
import timber.log.Timber

class TimeNodeBottomSheetDialogFragment : BaseBottomSheetViewDialogFragment<TimeNodeBottomSheetView>() {

  private val viewModel: TimeNodeViewModel by viewModel()
  private var popupJob: Job? = null
  private var updatesPopup: SnapshotContributionUpdatesPopup? = null
  private val managementMode get() = arguments?.getBoolean("manage") == true
  private var autoRemoveDialog: AlertDialog? = null
  private var loadingDialog: AlertDialog? = null

  override fun initRootView(): TimeNodeBottomSheetView = TimeNodeBottomSheetView(requireContext())

  override fun init() {
    maxPeekHeightPercentage = 0.75f
    isInitialLandscapeExpansionEnabled = false
    viewModel.bind(getString(if (managementMode) R.string.dialog_title_select_to_delete else R.string.dialog_title_change_timestamp))
    viewLifecycleOwner.lifecycleScope.launch {
      viewModel.uiState.collect(::render)
    }
  }

  private fun render(state: TimeNodeBottomSheetState) {
    if (state.contributionData == null) {
      popupJob?.cancel()
      updatesPopup?.dismissImmediately()
      updatesPopup = null
    }
    root.bind(state, ::handleAction)
    if (state.updating && loadingDialog == null) {
      loadingDialog = UiUtils.createLoadingDialog(requireActivity()).also { it.show() }
    } else if (!state.updating) {
      loadingDialog?.dismiss()
      loadingDialog = null
    }
    if (state.updateFailed) {
      Toasty.showLong(requireContext(), R.string.snapshot_history_update_failed)
      viewModel.acknowledgeFailure()
    }
    if (state.closeRequested) dismissAllowingStateLoss()
  }

  private fun handleAction(action: TimeNodeBottomSheetAction) {
    popupJob?.cancel()
    updatesPopup?.dismissImmediately()
    when (action) {
      is TimeNodeBottomSheetAction.SelectItem -> {
        val timestamp = action.item.timestamp
        viewModel.select(timestamp)
        root.scrollToSnapshot(timestamp)
        val header = viewModel.uiState.value.header
        when {
          managementMode -> action.item.historyRevision?.let { confirmDeletion(SnapshotDropTarget(timestamp, it)) }

          header is TimeNodeHeaderState.AddApk -> {
            parentFragmentManager.setFragmentResult(RESULT, bundleOf(LEFT to header.isLeft, TIMESTAMP to timestamp))
            dismiss()
          }

          else -> parentFragmentManager.setFragmentResult(RESULT, bundleOf(TIMESTAMP to timestamp))
        }
      }

      is TimeNodeBottomSheetAction.SelectTile -> {
        viewModel.selectTile(action.dayContribution)
        showContributionUpdatesPopup(action.dayContribution, action.anchorRect)
      }

      is TimeNodeBottomSheetAction.AddApk -> {
        parentFragmentManager.setFragmentResult(RESULT, bundleOf(LEFT to action.isLeft))
        dismiss()
      }

      is TimeNodeBottomSheetAction.SetAutoRemoveEnabled -> {
        if (action.enabled) {
          showAutoRemoveThresholdDialog()
        } else {
          viewModel.disableRetention()
          recordAutoRemoveChanged(checked = false, threshold = -1)
        }
      }
    }
  }

  private fun showAutoRemoveThresholdDialog() {
    val owner = viewLifecycleOwnerLiveData.value ?: return
    val ctw = context as? ContextThemeWrapper
    if (ctw == null) {
      root.bind(viewModel.uiState.value, ::handleAction)
      return
    }

    var confirmedThreshold: Int? = null
    val dialog = UiUtils.createSnapshotAutoRemoveThresholdDialog(
      ctw,
      (viewModel.uiState.value.header as TimeNodeHeaderState.AutoRemove).threshold
    ) { threshold ->
      if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.CREATED)) return@createSnapshotAutoRemoveThresholdDialog
      confirmedThreshold = threshold
      recordAutoRemoveChanged(checked = true, threshold = threshold)
    }
    autoRemoveDialog = dialog
    dialog.setOnDismissListener {
      if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.CREATED)) return@setOnDismissListener
      autoRemoveDialog = null
      val threshold = confirmedThreshold
      if (threshold == null) {
        root.bind(viewModel.uiState.value, ::handleAction)
      } else {
        viewModel.retainLatest(threshold)
      }
    }
    dialog.show()
  }

  private fun recordAutoRemoveChanged(
    checked: Boolean,
    threshold: Int
  ) {
    val content = if (threshold <= 0) {
      getString(R.string.album_item_management_snapshot_auto_remove_default_title)
    } else {
      getString(
        R.string.album_item_management_snapshot_auto_remove_specific_title,
        threshold
      )
    }
    Telemetry.recordEvent(
      Constants.Event.SNAPSHOT_ADVANCED_MENU_ITEM_CHANGED,
      mapOf(
        Telemetry.Param.CONTENT to content,
        Telemetry.Param.VALUE to checked
      )
    )
  }

  private fun confirmDeletion(target: SnapshotDropTarget) {
    val host = requireActivity()
    BaseAlertDialogBuilder(host)
      .setTitle(R.string.dialog_title_confirm_to_delete)
      .setMessage(getString(R.string.dialog_message_confirm_to_delete, viewModel.formatTimestamp(target.timestamp)))
      .setNegativeButton(android.R.string.cancel, null)
      .setPositiveButton(R.string.dialog_action_delete) { _, _ ->
        viewModel.delete(target)
      }
      .show()
  }

  private fun showContributionUpdatesPopup(
    dayContribution: DayContribution,
    anchorRect: Rect
  ) {
    popupJob?.cancel()
    updatesPopup?.dismissImmediately()
    popupJob = viewLifecycleOwner.lifecycleScope.launch {
      val iconSources = if (dayContribution.updatedApps.isEmpty()) {
        emptyMap()
      } else {
        viewModel.iconSources(dayContribution.updatedApps.map { it.packageName })
      }
      if (view == null || !isAdded || isStateSaved) return@launch
      updatesPopup = SnapshotContributionUpdatesPopup(
        host = root,
        anchorRect = anchorRect,
        dayContribution = dayContribution,
        packageIconSources = iconSources,
        onItemClick = ::navigateToSnapshotDetail
      ).also { it.show() }
    }
  }

  private fun navigateToSnapshotDetail(app: SnapshotUpdatedAppItem) {
    val ctw = context as? ContextThemeWrapper ?: activity ?: return
    viewLifecycleOwner.lifecycleScope.launch {
      val dialog = UiUtils.createLoadingDialog(ctw)
      dialog.show()
      val diffItem = try {
        runCatching {
          viewModel.diffFor(app)
        }.getOrElseRecoverable { e ->
          Timber.w(e, "Failed to open contribution detail")
          null
        }
      } finally {
        dialog.dismiss()
      }

      if (!isAdded || isStateSaved) {
        return@launch
      }

      if (diffItem != null) {
        ctw.launchSnapshotDetail(viewLifecycleOwner, diffItem)
      } else {
        Toasty.showLong(ctw, R.string.toast_cant_open_app)
      }
    }
  }

  override fun onDestroyView() {
    autoRemoveDialog?.setOnDismissListener(null)
    autoRemoveDialog?.dismiss()
    autoRemoveDialog = null
    loadingDialog?.dismiss()
    loadingDialog = null
    popupJob?.cancel()
    updatesPopup?.dismissImmediately()
    updatesPopup = null
    super.onDestroyView()
  }

  companion object {
    const val RESULT = "snapshot.timeNode"
    const val TIMESTAMP = "timestamp"
    const val LEFT = "left"

    fun newInstance(selectedTimestamp: Long = 0L, manage: Boolean = false) = TimeNodeBottomSheetDialogFragment().putArguments(
      "manage" to manage,
      TimeNodeViewModel.SELECTED to selectedTimestamp
    )

    fun comparison(isLeft: Boolean) = TimeNodeBottomSheetDialogFragment().putArguments(TimeNodeViewModel.LEFT_SIDE to isLeft)
  }
}
