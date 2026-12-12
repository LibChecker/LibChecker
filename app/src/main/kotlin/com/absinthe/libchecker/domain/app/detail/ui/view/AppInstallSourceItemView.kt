package com.absinthe.libchecker.domain.app.detail.ui.view

import android.content.Context
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.view.isVisible
import androidx.core.view.setPadding
import coil3.load
import com.absinthe.libchecker.R
import com.absinthe.libchecker.databinding.LayoutInstallSourceStatusBinding
import com.absinthe.libchecker.domain.app.detail.model.AppInstallSourceAction
import com.absinthe.libchecker.domain.app.detail.model.AppInstallSourceItemContent
import com.absinthe.libchecker.domain.app.detail.model.AppInstallSourceItemDisplay
import com.absinthe.libchecker.domain.app.detail.ui.binder.RelatedAppItemBinder
import com.absinthe.libchecker.utils.extensions.applyCondensedSingleLine
import com.absinthe.libchecker.utils.extensions.applySingleLineEndEllipsize
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.getColorStateListByAttr
import com.absinthe.libchecker.utils.extensions.setSmoothRoundCorner
import com.absinthe.libchecker.view.app.AppIconPlaceholder
import com.absinthe.libchecker.view.app.AppItemView

class AppInstallSourceItemView(
  context: Context,
  initialTitle: CharSequence = ""
) : LinearLayout(context) {

  private val relatedAppItemBinder = RelatedAppItemBinder()
  private var statusBinding: LayoutInstallSourceStatusBinding? = null

  private val titleView = AppCompatTextView(
    ContextThemeWrapper(context, R.style.TextView_SansSerifMedium)
  ).apply {
    layoutParams = LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT,
      ViewGroup.LayoutParams.WRAP_CONTENT
    ).also {
      it.topMargin = 8.dp
    }
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
    text = initialTitle
  }

  private val packageView = AppItemView(context).apply {
    layoutParams = LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT,
      ViewGroup.LayoutParams.WRAP_CONTENT
    ).also {
      it.topMargin = 8.dp
    }
    setSmoothRoundCorner(12.dp)
    strokeWidth = 1.dp
    strokeColor = context.getColorByAttr(com.google.android.material.R.attr.colorOutlineVariant)
    setCardBackgroundColor(context.getColorStateListByAttr(com.google.android.material.R.attr.colorSurfaceContainerHigh))
  }

  init {
    orientation = VERTICAL
    addView(titleView)
    addView(packageView)
  }

  fun bind(
    display: AppInstallSourceItemDisplay,
    onAction: (AppInstallSourceAction) -> Unit
  ) {
    titleView.text = display.title
    val isStatus = display.content is AppInstallSourceItemContent.Status
    packageView.container.isVisible = !isStatus
    statusBinding?.root?.isVisible = isStatus
    when (val content = display.content) {
      is AppInstallSourceItemContent.Status -> bindStatus(content)

      is AppInstallSourceItemContent.RelatedApp -> {
        useRelatedAppTextLayout()
        relatedAppItemBinder.bind(
          appItemView = packageView,
          title = display.title,
          data = content.data
        ) {
          display.action?.let(onAction)
        }
      }

      is AppInstallSourceItemContent.ShizukuPrompt -> bindShizukuPrompt(content)
    }
    packageView.setItemContentDescription(display.contentDescription)
    val action = display.action
    if (action == null) {
      packageView.setOnClickListener(null)
      packageView.isClickable = false
    } else {
      packageView.setOnClickListener { onAction(action) }
    }
  }

  private fun bindStatus(status: AppInstallSourceItemContent.Status) {
    val binding = statusBinding ?: LayoutInstallSourceStatusBinding.inflate(LayoutInflater.from(context), packageView, true)
      .also { statusBinding = it }
    binding.installSourceIcon.apply {
      if (status.iconRes == R.drawable.ic_install_source_unknown) {
        setBackgroundResource(R.drawable.bg_circle_secondary_container)
        setPadding(8.dp)
        imageTintList = context.getColorStateListByAttr(com.google.android.material.R.attr.colorOnPrimaryContainer)
      } else {
        background = null
        setPadding(0)
        imageTintList = null
      }
      setImageResource(status.iconRes ?: AppIconPlaceholder.resourceId)
    }
    binding.installSourceLabel.text = status.label
    binding.installSourceDescription.text = status.description
    binding.installSourceDescription.isVisible = status.description != null
  }

  private fun bindShizukuPrompt(prompt: AppInstallSourceItemContent.ShizukuPrompt) {
    packageView.container.apply {
      packageName.maxLines = Int.MAX_VALUE
      packageName.ellipsize = null
      versionInfo.maxLines = Int.MAX_VALUE
      versionInfo.ellipsize = null
      icon.load(com.absinthe.lc.rulesbundle.R.drawable.ic_lib_shizuku)
      setAppName(prompt.name)
      setPackageName(prompt.usage)
      setVersionInfo(prompt.detail)
      abiInfo.isVisible = false
      setBadge(null)
    }
  }

  private fun useRelatedAppTextLayout() {
    packageView.container.apply {
      packageName.applySingleLineEndEllipsize()
      versionInfo.applyCondensedSingleLine()
    }
  }
}
