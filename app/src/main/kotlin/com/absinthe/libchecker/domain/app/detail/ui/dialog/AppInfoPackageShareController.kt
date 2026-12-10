package com.absinthe.libchecker.domain.app.detail.ui.dialog

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.absinthe.libchecker.R
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.app.detail.presentation.DetailOperationState
import com.absinthe.libchecker.domain.app.detail.presentation.DetailOperationState.State
import com.absinthe.libchecker.domain.app.repository.AppDetailSettingsRepository
import com.absinthe.libchecker.utils.Telemetry
import com.absinthe.libchecker.utils.Toasty
import com.absinthe.libchecker.utils.UiUtils
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import timber.log.Timber

internal class AppInfoPackageShareController(private val activity: FragmentActivity) {
  private val settings: AppDetailSettingsRepository by activity.inject()
  private lateinit var operations: DetailOperationState
  private val exportDocument = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
    operations.destination(result.data?.data?.takeIf { result.resultCode == Activity.RESULT_OK })
  }

  fun bind(operations: DetailOperationState, saved: Bundle?) {
    this.operations = operations
    operations.restore(activity.cacheDir, saved)
    activity.lifecycleScope.launch {
      activity.repeatOnLifecycle(Lifecycle.State.RESUMED) {
        var loading: AlertDialog? = null
        try {
          operations.state.collect { state ->
            loading?.dismiss()
            loading = null
            when (state) {
              is State.Preparing, State.Extracting, State.Writing -> loading = UiUtils.createLoadingDialog(activity).also { it.show() }

              is State.Ready -> if (operations.claim(state)) launchAction(state)

              is State.Extracted -> if (operations.acknowledge(state)) {
                Toasty.showShort(activity, if (state.success) R.string.lib_detail_elf_extract_success else R.string.lib_detail_elf_extract_failed)
              }

              State.Exported -> if (operations.acknowledge(state)) record("Export APK")

              State.Failed -> if (operations.acknowledge(state)) showFailure()

              else -> Unit
            }
          }
        } finally {
          loading?.dismiss()
        }
      }
    }
  }

  fun save(out: Bundle) {
    if (::operations.isInitialized) operations.save(out)
  }

  private fun launchAction(ready: State.Ready) {
    runCatching {
      if (ready.export) {
        exportDocument.launch(ready.action.exportIntent)
        settings.longTapShareButtonTip = true
      } else {
        if (!settings.longTapShareButtonTip) {
          Toasty.showLong(activity, R.string.toast_long_tap_share_button_tip)
        }
        activity.startActivity(Intent.createChooser(ready.action.shareIntent, null))
        record("Share")
        val tag = AppInfoBottomSheetDialogFragment::class.java.name
        (activity.supportFragmentManager.findFragmentByTag(tag) as? AppInfoBottomSheetDialogFragment)?.dismiss()
      }
    }.onFailure { error ->
      if (error !is Exception) throw error
      if (ready.export) operations.destination(null)
      Timber.w(error, "Cannot start APK action")
      showFailure()
    }
  }

  private fun showFailure() {
    Toasty.showShort(activity, R.string.package_operation_failed)
  }

  private fun record(action: String) {
    Telemetry.recordEvent(
      Constants.Event.APP_INFO_BOTTOM_SHEET,
      mapOf(Telemetry.Param.CONTENT to "Unknown", "Action" to action)
    )
  }
}
