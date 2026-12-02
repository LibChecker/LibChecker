package com.absinthe.libchecker.domain.snapshot.list.ui.view

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.text.Spannable
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.style.ImageSpan
import android.view.ViewGroup
import androidx.annotation.DrawableRes
import androidx.appcompat.widget.AppCompatImageView
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.text.buildSpannedString
import androidx.core.text.inSpans
import androidx.core.view.isVisible
import androidx.core.view.marginStart
import coil3.dispose
import coil3.load
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.snapshot.display.SnapshotAbiDisplayData
import com.absinthe.libchecker.domain.snapshot.display.SnapshotAbiDisplayItem
import com.absinthe.libchecker.domain.snapshot.display.SnapshotUpdateTimeDisplayData
import com.absinthe.libchecker.domain.snapshot.display.SnapshotUpdateTimeText
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotItemAppNameDisplayData
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotItemCardPresentation
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotItemDisplayData
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotItemPackageSizeDisplayData
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotItemPackageStateLabel
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotItemStateIndicatorData
import com.absinthe.libchecker.domain.snapshot.model.SnapshotPackageIconSource
import com.absinthe.libchecker.domain.snapshot.ui.view.SnapshotPackageSizeLineBreaker
import com.absinthe.libchecker.utils.extensions.applyCondensedSingleLine
import com.absinthe.libchecker.utils.extensions.applyCondensedTypeface
import com.absinthe.libchecker.utils.extensions.applySingleLineEndEllipsize
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.getDimensionPixelSize
import com.absinthe.libchecker.utils.extensions.getDrawable
import com.absinthe.libchecker.utils.extensions.getResourceIdByAttr
import com.absinthe.libchecker.utils.extensions.setAlphaForAll
import com.absinthe.libchecker.utils.extensions.setOrHighlightText
import com.absinthe.libchecker.utils.extensions.setSmoothRoundCorner
import com.absinthe.libchecker.utils.extensions.visibleHeight
import com.absinthe.libchecker.view.AViewGroup
import com.absinthe.libchecker.view.span.CenterAlignImageSpan
import com.google.android.material.card.MaterialCardView
import kotlin.math.roundToInt

class SnapshotItemView(
  context: Context,
  @DrawableRes placeholderIconRes: Int = R.drawable.ic_icon_blueprint
) : MaterialCardView(context) {

  private val container = SnapshotItemContainerView(context, placeholderIconRes).apply {
    val padding = context.getDimensionPixelSize(R.dimen.main_card_padding)
    val horizontalPadding = context.getDimensionPixelSize(R.dimen.main_list_horizontal_padding)
    setPadding(horizontalPadding, padding, horizontalPadding, padding)
  }

  init {
    layoutParams = ViewGroup.LayoutParams(
      LayoutParams.MATCH_PARENT,
      LayoutParams.WRAP_CONTENT
    )
    addView(container)
  }

  fun render(data: SnapshotItemDisplayData) {
    val isNewOrDeleted = data.isNewInstalled || data.isDeleted
    setCardPresentation(data.cardPresentation)
    container.apply {
      setIconSource(data.iconSource)
      setDeleted(data.isDeleted)
      setStateIndicator(
        data = data.stateIndicator,
        isNewOrDeleted = isNewOrDeleted
      )
      setAppNameDisplay(
        data = data.appName,
        highlightText = data.highlightText
      )
      setPackageNameDisplay(data.packageName, data.highlightText)
      setVersionDisplay(data.versionInfo)
      setPackageSizeDisplay(data.packageSize)
      setApiDisplay(data.apiText)
      setAbiDisplay(
        abiDisplayData = data.abi.abiDisplayData,
        showChangedAbi = data.abi.showChangedAbi,
        tintChangedAbiBadge = data.abi.tintChangedAbiBadge
      )
      setUpdateTimeDisplay(data.updateTimeDisplayData)
    }
    contentDescription = data.contentDescription
  }

  fun setPlaceholderIconResource(@DrawableRes placeholderIconRes: Int) {
    container.setPlaceholderIconResource(placeholderIconRes)
  }

  fun setPlaceholderIconDrawable(placeholderIconDrawable: Drawable?) {
    container.setPlaceholderIconDrawable(placeholderIconDrawable)
  }

  private fun setCardPresentation(cardPresentation: SnapshotItemCardPresentation) {
    when (cardPresentation) {
      SnapshotItemCardPresentation.Normal -> {
        strokeColor = Color.TRANSPARENT
        radius = 0f
      }

      SnapshotItemCardPresentation.Rounded -> {
        setSmoothRoundCorner(16.dp)
        strokeColor = context.getColorByAttr(com.google.android.material.R.attr.colorOutlineVariant)
      }
    }
  }

  class SnapshotItemContainerView(
    context: Context,
    @DrawableRes placeholderIconRes: Int
  ) : AViewGroup(context) {

    @DrawableRes private var placeholderIconRes = placeholderIconRes
    private var placeholderIconDrawable: Drawable? = null
    private var iconSource: SnapshotPackageIconSource? = null

    val icon = AppCompatImageView(context).apply {
      val iconSize = context.getDimensionPixelSize(R.dimen.app_icon_size)
      layoutParams = LayoutParams(iconSize, iconSize)
      importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
      addView(this)
    }

    val appName = AppCompatTextView(context).apply {
      layoutParams = LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
      ).also {
        it.marginStart = 8.dp
      }
      setTextAppearance(context.getResourceIdByAttr(com.google.android.material.R.attr.textAppearanceTitleMedium))
      setTextColor(context.getColorByAttr(com.google.android.material.R.attr.colorOnSurface))
      addView(this)
    }

    val packageName = AppCompatTextView(context).apply {
      layoutParams = LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
      )
      setTextAppearance(context.getResourceIdByAttr(com.google.android.material.R.attr.textAppearanceBodySmallEmphasized))
      setTextColor(context.getColorByAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
      applySingleLineEndEllipsize()
      addView(this)
    }

    val versionInfo = AppCompatTextView(context).apply {
      layoutParams = LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
      )
      setTextAppearance(context.getResourceIdByAttr(com.google.android.material.R.attr.textAppearanceLabelSmall))
      setTextColor(context.getColorByAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
      applyCondensedTypeface()
      letterSpacing = 0f
      addView(this)
    }

    val packageSizeInfo = AppCompatTextView(context).apply {
      layoutParams = LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
      )
      setTextAppearance(context.getResourceIdByAttr(com.google.android.material.R.attr.textAppearanceLabelSmall))
      setTextColor(context.getColorByAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
      applyCondensedSingleLine()
      setSingleLine(false)
      setHorizontallyScrolling(false)
      maxLines = Int.MAX_VALUE
      ellipsize = null
      addView(this)
    }
    private val packageSizeLineBreaker = SnapshotPackageSizeLineBreaker(packageSizeInfo)

    val apisInfo = AppCompatTextView(context).apply {
      layoutParams = LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
      )
      setTextAppearance(context.getResourceIdByAttr(com.google.android.material.R.attr.textAppearanceLabelSmall))
      setTextColor(context.getColorByAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
      applyCondensedSingleLine()
      addView(this)
    }

    val abiInfo = AppCompatTextView(context).apply {
      layoutParams = LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
      )
      clipChildren = false
      setTextAppearance(context.getResourceIdByAttr(com.google.android.material.R.attr.textAppearanceLabelSmall))
      setTextColor(context.getColorByAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
      applyCondensedSingleLine()
      addView(this)
    }

    val updateTime = AppCompatTextView(context).apply {
      layoutParams = LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
      )
      setTextAppearance(context.getResourceIdByAttr(com.google.android.material.R.attr.textAppearanceLabelSmall))
      setTextColor(context.getColorByAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
      applyCondensedSingleLine()
      addView(this)
    }

    val stateIndicator = SnapshotStateIndicatorView(context).apply {
      layoutParams = LayoutParams(5.dp, ViewGroup.LayoutParams.MATCH_PARENT)
      importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
      addView(this)
    }

    fun setIconSource(iconSource: SnapshotPackageIconSource?) {
      this.iconSource = iconSource
      when (iconSource) {
        is SnapshotPackageIconSource.InstalledPackage -> icon.load(iconSource.packageInfo)

        SnapshotPackageIconSource.Fallback,
        null -> loadPlaceholderIcon()
      }
    }

    fun setPlaceholderIconResource(@DrawableRes placeholderIconRes: Int) {
      if (this.placeholderIconRes == placeholderIconRes && placeholderIconDrawable == null) {
        return
      }
      this.placeholderIconRes = placeholderIconRes
      placeholderIconDrawable = null
      if (iconSource !is SnapshotPackageIconSource.InstalledPackage) {
        loadPlaceholderIcon()
      }
    }

    fun setPlaceholderIconDrawable(placeholderIconDrawable: Drawable?) {
      this.placeholderIconDrawable = placeholderIconDrawable
      if (iconSource !is SnapshotPackageIconSource.InstalledPackage) {
        loadPlaceholderIcon()
      }
    }

    private fun loadPlaceholderIcon() {
      val drawable = placeholderIconDrawable
      if (drawable == null) {
        icon.load(placeholderIconRes)
      } else {
        icon.dispose()
        icon.setImageDrawable(drawable)
      }
    }

    fun setDeleted(isDeleted: Boolean) {
      setAlphaForAll(if (isDeleted) 0.7f else 1.0f)
    }

    fun setStateIndicator(
      data: SnapshotItemStateIndicatorData,
      isNewOrDeleted: Boolean
    ) {
      if (data.animate) {
        stateIndicator.startDemoAnimation()
        return
      }

      stateIndicator.stopDemoAnimation()
      if (isNewOrDeleted) {
        stateIndicator.added = false
        stateIndicator.removed = false
        stateIndicator.changed = false
        stateIndicator.moved = false
      } else {
        stateIndicator.setSnapshotStateCounts(
          data.added,
          data.removed,
          data.changed,
          data.moved
        )
      }
    }

    fun setAppNameDisplay(
      data: SnapshotItemAppNameDisplayData,
      highlightText: String
    ) {
      val appNameLabel = buildSpannedString {
        append(data.text)
        if (data.showTrackIcon) {
          R.drawable.ic_track_two_tone.getDrawable(context)?.mutate()?.let { marker ->
            val size = appName.textSize.roundToInt()
            marker.setBounds(0, 0, size, size)
            marker.setTint(context.getColorByAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
            append('\u00A0')
            inSpans(CenterAlignImageSpan(marker)) { append('\uFFFC') }
          }
        }
      }
      appName.setOrHighlightText(appNameLabel, highlightText)
      appendPackageStateLabel(data.packageStateLabel)
    }

    fun setPackageNameDisplay(text: CharSequence, highlightText: String) {
      packageName.setOrHighlightText(text, highlightText)
    }

    private fun appendPackageStateLabel(packageStateLabel: SnapshotItemPackageStateLabel?) {
      val labelDrawable = when (packageStateLabel) {
        SnapshotItemPackageStateLabel.New -> R.drawable.ic_label_new_package
        SnapshotItemPackageStateLabel.Deleted -> R.drawable.ic_label_deleted_package
        null -> return
      }.getDrawable(context) ?: return
      val spanString = SpannableString("   ")
      spanString.setSpan(
        CenterAlignImageSpan(
          labelDrawable.also {
            it.setBounds(0, 0, it.intrinsicWidth, it.intrinsicHeight)
          }
        ),
        1,
        2,
        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
      )
      appName.text = SpannableStringBuilder(appName.text).append(spanString)
    }

    fun setVersionDisplay(text: CharSequence) {
      versionInfo.text = text
    }

    fun setAbiDisplay(
      abiDisplayData: SnapshotAbiDisplayData,
      showChangedAbi: Boolean,
      tintChangedAbiBadge: Boolean
    ) {
      val builder = SpannableStringBuilder(
        buildAbiSpanString(
          item = abiDisplayData.old,
          tintBadge = false,
          tintAbiLabels = tintChangedAbiBadge
        )
      )
      if (showChangedAbi) {
        val changedAbiSpanString = abiDisplayData.new?.let {
          buildAbiSpanString(
            item = it,
            tintBadge = true,
            tintAbiLabels = tintChangedAbiBadge
          )
        } ?: SpannableString("")
        builder.append(" $ABI_CHANGE_ARROW ").append(changedAbiSpanString)
      }
      abiInfo.text = builder
    }

    fun setPackageSizeDisplay(data: SnapshotItemPackageSizeDisplayData?) {
      if (data == null) {
        packageSizeInfo.isVisible = false
        clearPackageSizeText()
        return
      }

      packageSizeInfo.isVisible = true
      setPackageSizeText(data.text, data.breakStart)
    }

    fun setApiDisplay(text: CharSequence) {
      apisInfo.text = text
    }

    fun setUpdateTimeDisplay(updateTimeDisplayData: SnapshotUpdateTimeDisplayData?) {
      updateTime.isVisible = updateTimeDisplayData != null
      if (updateTimeDisplayData == null) {
        updateTime.text = null
        return
      }

      updateTime.text = when (val text = updateTimeDisplayData.text) {
        SnapshotUpdateTimeText.Preinstalled -> context.getString(R.string.snapshot_preinstalled_app)

        is SnapshotUpdateTimeText.LastUpdated ->
          context.getString(R.string.format_last_updated).format(text.timeText)
      }
      if (updateTimeDisplayData.isApexPackage) {
        updateTime.append(", APEX")
      }
    }

    fun setPackageSizeText(text: CharSequence, breakStart: Int) {
      packageSizeLineBreaker.setText(text, breakStart)
    }

    fun clearPackageSizeText() {
      packageSizeLineBreaker.clear()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
      super.onMeasure(widthMeasureSpec, heightMeasureSpec)
      autoMeasureChildren()
      val textWidth =
        measuredWidth - paddingStart - paddingEnd - icon.measuredWidth - 5.dp - appName.marginStart
      if (appName.measuredWidth > textWidth) {
        appName.measure(textWidth.toExactlyMeasureSpec(), appName.defaultHeightMeasureSpec(this))
      }
      if (packageName.measuredWidth > textWidth) {
        packageName.measure(textWidth.toExactlyMeasureSpec(), packageName.defaultHeightMeasureSpec(this))
      }
      if (versionInfo.measuredWidth > textWidth) {
        versionInfo.measure(textWidth.toExactlyMeasureSpec(), versionInfo.defaultHeightMeasureSpec(this))
      }
      if (packageSizeInfo.isVisible) {
        packageSizeLineBreaker.apply(textWidth)
        packageSizeInfo.measure(textWidth.toExactlyMeasureSpec(), packageSizeInfo.defaultHeightMeasureSpec(this))
      }
      if (apisInfo.measuredWidth > textWidth) {
        apisInfo.measure(textWidth.toExactlyMeasureSpec(), apisInfo.defaultHeightMeasureSpec(this))
      }
      if (updateTime.measuredWidth > textWidth) {
        updateTime.measure(textWidth.toExactlyMeasureSpec(), updateTime.defaultHeightMeasureSpec(this))
      }
      if (abiInfo.measuredWidth > textWidth) {
        abiInfo.measure(textWidth.toExactlyMeasureSpec(), abiInfo.defaultHeightMeasureSpec(this))
      }

      setMeasuredDimension(
        measuredWidth,
        (
          paddingTop +
            appName.measuredHeight +
            packageName.measuredHeight +
            versionInfo.measuredHeight +
            packageSizeInfo.visibleHeight() +
            apisInfo.measuredHeight +
            updateTime.visibleHeight() +
            abiInfo.measuredHeight +
            paddingBottom
          )
      )
      stateIndicator.measure(
        stateIndicator.defaultWidthMeasureSpec(this),
        (measuredHeight - paddingTop - paddingBottom).toExactlyMeasureSpec()
      )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
      icon.layout(paddingStart, icon.toVerticalCenter(this))
      val appNameXOffset = paddingStart + icon.measuredWidth + appName.marginStart
      appName.layout(appNameXOffset, paddingTop)
      packageName.layout(appNameXOffset, appName.bottom)
      versionInfo.layout(appNameXOffset, packageName.bottom)
      packageSizeInfo.layout(appNameXOffset, versionInfo.bottom)
      apisInfo.layout(
        appNameXOffset,
        if (packageSizeInfo.isVisible) packageSizeInfo.bottom else versionInfo.bottom
      )
      updateTime.layout(appNameXOffset, apisInfo.bottom)
      abiInfo.layout(
        appNameXOffset,
        if (updateTime.isVisible) updateTime.bottom else apisInfo.bottom
      )
      stateIndicator.layout(
        paddingEnd,
        stateIndicator.toVerticalCenter(this),
        fromRight = true
      )
    }
  }
}

private const val ABI_CHANGE_ARROW = "→"

private fun SnapshotItemView.SnapshotItemContainerView.buildAbiSpanString(
  item: SnapshotAbiDisplayItem,
  tintBadge: Boolean,
  tintAbiLabels: Boolean
): SpannableString {
  val badgeRes = item.badgeRes ?: return SpannableString(item.text)
  var paddingString = "  ${item.text}"
  if (item.isMultiArch) {
    paddingString = "  $paddingString"
  }
  val spanString = SpannableString(paddingString)
  badgeRes.getDrawable(context)?.let {
    if (tintBadge) {
      if (tintAbiLabels) {
        if (badgeRes == R.drawable.ic_abi_label_64bit) {
          it.setTint(context.getColorByAttr(androidx.appcompat.R.attr.colorPrimary))
        } else {
          it.setTint(context.getColorByAttr(com.google.android.material.R.attr.colorTertiary))
        }
      } else {
        it.setTint(context.getColorByAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
      }
    }
    it.setBounds(0, 0, it.intrinsicWidth, it.intrinsicHeight)
    spanString.setSpan(CenterAlignImageSpan(it), 0, 1, ImageSpan.ALIGN_BOTTOM)
  }
  if (item.isMultiArch) {
    R.drawable.ic_multi_arch.getDrawable(context)?.let {
      it.setBounds(0, 0, it.intrinsicWidth, it.intrinsicHeight)
      spanString.setSpan(CenterAlignImageSpan(it), 2, 3, ImageSpan.ALIGN_BOTTOM)
    }
  }
  return spanString
}
