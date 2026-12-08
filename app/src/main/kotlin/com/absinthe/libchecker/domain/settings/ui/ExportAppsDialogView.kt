package com.absinthe.libchecker.domain.settings.ui

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.widget.ImageView
import androidx.appcompat.widget.AppCompatImageView
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.view.isVisible
import com.absinthe.libchecker.R
import com.absinthe.libchecker.constant.URLManager
import com.absinthe.libchecker.domain.settings.model.ExportAppsDialogAction
import com.absinthe.libchecker.domain.settings.model.ExportAppsDialogState
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.openUrlInBrowser
import com.absinthe.libchecker.view.app.BottomSheetScaffoldView
import com.absinthe.libraries.utils.manager.SystemBarManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator

class ExportAppsDialogView(context: Context) : BottomSheetScaffoldView(context) {

  private var onAction: (ExportAppsDialogAction) -> Unit = {}

  private val status = AppCompatTextView(context).apply { gravity = Gravity.CENTER }

  private val progressIndicator = LinearProgressIndicator(
    ContextThemeWrapper(context, R.style.App_Widget_M3E_LinearProgressIndicator_Wavy)
  ).apply {
    layoutParams = LayoutParams(300.dp, LayoutParams.WRAP_CONTENT).apply {
      topMargin = 14.dp
    }
    max = 100
    progress = 0
    isIndeterminate = false
    isVisible = false
  }

  private val webUiPreview = AppCompatImageView(context).apply {
    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 170.dp).apply {
      bottomMargin = 8.dp
      leftMargin = 16.dp
      rightMargin = 16.dp
    }
    scaleType = ImageView.ScaleType.FIT_CENTER
    adjustViewBounds = true
    setImageResource(R.drawable.ic_webui_skeleton_preview)
    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
  }

  private val exportButton = MaterialButton(context).apply {
    layoutParams = LayoutParams(300.dp, LayoutParams.WRAP_CONTENT).apply {
      topMargin = 16.dp
    }
    setText(R.string.export_apps_start)
  }

  init {
    gravity = Gravity.CENTER_HORIZONTAL
    val padding = 16.dp
    setPadding(
      padding,
      padding,
      padding,
      (padding - SystemBarManager.navigationBarSize).coerceAtLeast(0)
    )
    header.title.text = context.getString(R.string.export_apps)
    addView(webUiPreview)
    addView(
      MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
        layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        setText(R.string.webui)
        setIconResource(R.drawable.ic_open_in_new)
        iconGravity = MaterialButton.ICON_GRAVITY_TEXT_END
        setOnClickListener { context.openUrlInBrowser(URLManager.WEBUI_PAGE) }
      }
    )
    addView(status)
    addView(progressIndicator)
    addView(exportButton)
    exportButton.setOnClickListener {
      onAction(ExportAppsDialogAction.PrimaryButtonClick)
    }
  }

  fun bind(
    state: ExportAppsDialogState,
    onAction: (ExportAppsDialogAction) -> Unit
  ) {
    this.onAction = onAction
    status.text = when (state) {
      is ExportAppsDialogState.Done -> if (state.partial > 0) {
        context.getString(R.string.export_apps_partial, state.count, state.partial)
      } else {
        context.getString(R.string.export_apps_success, state.count)
      }

      is ExportAppsDialogState.Incomplete -> {
        val reason = when {
          state.empty -> context.getString(R.string.export_apps_empty)
          state.reason != null -> context.getString(R.string.export_apps_failed, state.reason)
          else -> context.getString(R.string.export_apps_cancelled)
        }
        reason + "\n" + context.getString(R.string.export_apps_residual)
      }

      else -> ""
    }
    status.isVisible = status.text.isNotEmpty()
    when (state) {
      ExportAppsDialogState.Ready, is ExportAppsDialogState.Incomplete -> {
        progressIndicator.isVisible = false
        progressIndicator.isIndeterminate = false
        progressIndicator.progress = 0
        exportButton.isEnabled = true
        exportButton.setText(R.string.export_apps_start)
      }

      ExportAppsDialogState.Preparing -> {
        progressIndicator.isVisible = false
        exportButton.isEnabled = false
        exportButton.setText(R.string.export_apps_start)
      }

      is ExportAppsDialogState.Exporting -> {
        val progress = state.progress.coerceIn(0, 100)
        if (progress == 0) {
          progressIndicator.isIndeterminate = true
        } else {
          progressIndicator.setProgressCompat(progress, true)
        }
        progressIndicator.isVisible = true
        exportButton.isEnabled = state.canCancel
        exportButton.setText(android.R.string.cancel)
      }

      ExportAppsDialogState.Cancelling -> {
        exportButton.isEnabled = false
        exportButton.setText(R.string.export_apps_cancelling)
      }

      is ExportAppsDialogState.Done -> {
        progressIndicator.isVisible = true
        progressIndicator.setProgressCompat(100, true)
        exportButton.isEnabled = true
        exportButton.setText(android.R.string.ok)
      }
    }
  }
}
