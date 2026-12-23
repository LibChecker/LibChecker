package com.absinthe.libchecker.domain.app.detail.ui

import android.content.pm.ApplicationInfo
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.TextPaint
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.TtsSpan
import android.text.style.TypefaceSpan
import android.view.View
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.toBitmap
import androidx.core.text.buildSpannedString
import androidx.core.text.inSpans
import androidx.core.text.method.LinkMovementMethodCompat
import coil3.load
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.app.detail.action.IconSource
import com.absinthe.libchecker.domain.app.detail.header.AppDetailHeaderExtraInfo
import com.absinthe.libchecker.domain.app.detail.header.AppDetailHeaderTitleData
import com.absinthe.libchecker.domain.app.detail.header.DetailHeaderExtraInfoState
import com.absinthe.libchecker.domain.app.detail.header.DetailHeaderRenderState
import com.absinthe.libchecker.domain.app.detail.ui.view.DetailsTitleView
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.getDrawable
import com.absinthe.libchecker.utils.extensions.setLongClickCopiedToClipboard
import com.absinthe.libchecker.view.CollapsedToolbarView
import com.absinthe.libchecker.view.app.AppIdentityHeaderRenderState
import com.absinthe.libchecker.view.span.CenterAlignImageSpan
import com.absinthe.libraries.utils.utils.AntiShakeUtils
import me.zhanghai.android.appiconloader.AppIconLoader
import timber.log.Timber

class DetailHeaderBinder(
  private val detailsTitleView: DetailsTitleView,
  private val collapsedToolbarView: CollapsedToolbarView,
  private val blurView: View,
  private val onAppInfoClick: (String) -> Unit,
  private val onPackageSizeClick: () -> Unit
) {
  init {
    collapsedToolbarView.background = collapsedToolbarView.context.detailTitleRipple()
  }

  private var boundState: DetailHeaderRenderState? = null
  private var boundApplicationInfo: ApplicationInfo? = null
  internal var appBundleOwner: AppBundleOwner? = null
    private set

  fun bind(
    state: DetailHeaderRenderState,
    applicationInfo: ApplicationInfo?
  ) {
    val previousState = boundState
    if (previousState?.renderId != state.renderId || previousState.title != state.title || boundApplicationInfo !== applicationInfo) {
      bindTitle(state.title, applicationInfo)
    }
    if (previousState?.extraInfo != state.extraInfo) {
      bindExtraInfo(state.extraInfo)
    }
    boundState = state
    boundApplicationInfo = applicationInfo
  }

  private fun bindTitle(
    title: AppDetailHeaderTitleData,
    applicationInfo: ApplicationInfo?
  ) {
    val iconSize = detailsTitleView.resources.getDimensionPixelSize(R.dimen.lib_detail_icon_size)
    val archiveIdentity = title.archiveIdentity
    val iconBitmap = runCatching {
      if (archiveIdentity != null) {
        archiveIdentity.icon?.toBitmap(iconSize, iconSize)
      } else {
        applicationInfo?.let { AppIconLoader(iconSize, false, detailsTitleView.context).loadIcon(it) }
      }
    }.getOrElse { e ->
      if (e !is RuntimeException) throw e
      Timber.w(e, "Unable to load app detail icon")
      null
    }
    appBundleOwner = AppBundleOwner(
      packageName = title.packageName,
      label = title.appName?.takeIf(String::isNotBlank) ?: title.packageName,
      icon = iconBitmap
    )
    val icon = iconBitmap ?: R.drawable.ic_icon_blueprint
    collapsedToolbarView.apply {
      bindTitle(title.title)
      setIcon(icon)
      tooltipText = context.getString(R.string.further_operation)
      setTitleClickListener {
        if (!AntiShakeUtils.isInvalidClick(it)) onAppInfoClick(title.packageName)
      }
    }
    detailsTitleView.renderIdentity(
      AppIdentityHeaderRenderState(
        appName = title.appName,
        iconContentDescription = title.title,
        packageName = title.packageName,
        versionInfo = title.versionInfo
      )
    )
    detailsTitleView.iconView.apply {
      load(icon)
      if (title.isAppInfoAvailable) {
        setOnClickListener {
          if (AntiShakeUtils.isInvalidClick(it)) {
            return@setOnClickListener
          }
          onAppInfoClick(title.packageName)
        }
      } else {
        setOnClickListener(null)
      }
      val source = IconSource(title.packageName, archiveIdentity?.resourcesApp ?: applicationInfo)
      setDetailIconLongClick(blurView, source) {
        if (archiveIdentity != null) archiveIdentity.icon else applicationInfo?.loadIcon(context.packageManager)
      }
    }
  }

  private fun bindExtraInfo(extraInfo: DetailHeaderExtraInfoState) {
    val text = when (extraInfo) {
      DetailHeaderExtraInfoState.Loading,
      DetailHeaderExtraInfoState.Empty -> ""

      is DetailHeaderExtraInfoState.Android -> formatAndroid(extraInfo.value)

      is DetailHeaderExtraInfoState.Harmony -> formatHarmony(extraInfo)
    }
    detailsTitleView.extraInfoView.apply {
      movementMethod = if (extraInfo is DetailHeaderExtraInfoState.Android && extraInfo.value.hasSplits) {
        LinkMovementMethodCompat.getInstance()
      } else {
        null
      }
      this.text = text
      setLongClickCopiedToClipboard(text.toString().trimEnd())
    }
  }

  private fun formatAndroid(extraInfo: AppDetailHeaderExtraInfo): CharSequence = buildSpannedString {
    extraInfo.sharedUserId?.let { append("sharedUserId = ").appendLine(it) }
    appendLabel("Target: ")
    append(extraInfo.targetSdkInfo)
    appendLabel(" Min: ")
    append(extraInfo.minSdkInfo)
    appendLabel(" Compile: ")
    append(extraInfo.compileSdkInfo)
    append(' ')
    if (extraInfo.hasSplits) {
      val description = detailsTitleView.context.getString(R.string.app_bundle_total_size_description, extraInfo.sizeInfo)
      val sizeLink = object : ClickableSpan() {
        override fun onClick(widget: View) = onPackageSizeClick()

        // Keep the surrounding label and value colors when exposing this range as a link.
        override fun updateDrawState(ds: TextPaint) = Unit
      }
      inSpans(sizeLink, TtsSpan.TextBuilder(description).build()) {
        appendLabel("Size: ")
        inSpans(StyleSpan(Typeface.BOLD)) {
          append("∑ ").append(extraInfo.sizeInfo)
        }
        val textView = detailsTitleView.extraInfoView
        val icon = requireNotNull(R.drawable.ic_chevron_right.getDrawable(textView.context)).mutate()
        icon.isAutoMirrored = true
        icon.setLayoutDirection(detailsTitleView.layoutDirection)
        icon.setTint(textView.currentTextColor)
        icon.setBounds(0, 0, textView.lineHeight, textView.lineHeight)
        inSpans(CenterAlignImageSpan(icon)) { append(' ') }
      }
    } else {
      appendLabel("Size: ")
      append(extraInfo.sizeInfo)
    }
  }

  private fun formatHarmony(extraInfo: DetailHeaderExtraInfoState.Harmony): CharSequence = buildSpannedString {
    extraInfo.jointUserId?.let { append("jointUserId = ").appendLine(it) }
    appendLabel("Target: ")
    append(extraInfo.targetVersion)
    appendLabel(" Min: ")
    append(extraInfo.minSdkVersion)
  }

  private fun SpannableStringBuilder.appendLabel(label: String) {
    val labelColor = ColorUtils.blendARGB(
      detailsTitleView.extraInfoView.currentTextColor,
      detailsTitleView.context.getColorByAttr(com.google.android.material.R.attr.colorOnSurface),
      0.3f
    )
    inSpans(
      TypefaceSpan("sans-serif-condensed-medium"),
      ForegroundColorSpan(labelColor)
    ) {
      append(label)
    }
  }
}
