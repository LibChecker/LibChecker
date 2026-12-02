package com.absinthe.libchecker.domain.app.detail.ui.view

import android.content.Context
import android.graphics.Typeface
import android.text.Selection
import android.text.Spannable
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.appcompat.widget.AppCompatImageView
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.view.ViewCompat
import androidx.core.view.marginStart
import androidx.core.view.marginTop
import com.absinthe.libchecker.R
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.app.detail.ui.adapter.node.AbiLabelNode
import com.absinthe.libchecker.utils.extensions.applyCondensedSingleLine
import com.absinthe.libchecker.utils.extensions.applySingleLineEndEllipsize
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.getDimensionPixelSize
import com.absinthe.libchecker.utils.extensions.getResourceIdByAttr
import com.absinthe.libchecker.view.AViewGroup
import com.absinthe.libchecker.view.app.AlwaysMarqueeTextView
import com.absinthe.libchecker.view.app.AppIdentityHeaderRenderState
import com.absinthe.libchecker.view.app.AppIdentityHeaderRenderer
import com.google.android.flexbox.FlexDirection
import com.google.android.flexbox.FlexWrap
import com.google.android.flexbox.FlexboxLayout
import com.google.android.flexbox.JustifyContent

class DetailsTitleView(
  context: Context,
  attributeSet: AttributeSet? = null
) : AViewGroup(context, attributeSet) {

  val iconView = AppCompatImageView(context).apply {
    val iconSize = context.getDimensionPixelSize(R.dimen.lib_detail_icon_size)
    layoutParams = LayoutParams(iconSize, iconSize)
    addView(this)
  }

  val appNameView = AlwaysMarqueeTextView(context).apply {
    layoutParams = LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT,
      ViewGroup.LayoutParams.WRAP_CONTENT
    ).also {
      it.marginStart = context.getDimensionPixelSize(R.dimen.normal_padding)
    }
    setTextAppearance(context.getResourceIdByAttr(com.google.android.material.R.attr.textAppearanceTitleMedium))
    setTextColor(context.getColorByAttr(com.google.android.material.R.attr.colorOnSurface))
    addView(this)
  }

  val packageNameView = AppCompatTextView(context).apply {
    layoutParams = LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT,
      ViewGroup.LayoutParams.WRAP_CONTENT
    )
    setTextAppearance(context.getResourceIdByAttr(com.google.android.material.R.attr.textAppearanceBodyMedium))
    setTextColor(context.getColorByAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
    applySingleLineEndEllipsize()
    addView(this)
  }

  val versionInfoView = AppCompatTextView(context).apply {
    layoutParams = LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT,
      ViewGroup.LayoutParams.WRAP_CONTENT
    )
    setTextAppearance(context.getResourceIdByAttr(com.google.android.material.R.attr.textAppearanceBodySmall))
    setTextColor(context.getColorByAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
    applyCondensedSingleLine()
    addView(this)
  }

  private val identityHeaderRenderer = AppIdentityHeaderRenderer(
    iconView = iconView,
    appNameView = appNameView,
    packageNameView = packageNameView,
    versionInfoView = versionInfoView
  )

  val extraInfoView: AppCompatTextView = ExtraInfoTextView(context).apply {
    layoutParams = LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT,
      ViewGroup.LayoutParams.WRAP_CONTENT
    )
    setTextAppearance(context.getResourceIdByAttr(com.google.android.material.R.attr.textAppearanceBodySmall))
    setTextColor(context.getColorByAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
    typeface = Typeface.create("sans-serif-condensed", Typeface.NORMAL)
    letterSpacing = 0f
    addView(this)
  }

  internal fun renderIdentity(state: AppIdentityHeaderRenderState) {
    identityHeaderRenderer.render(state)
  }

  fun setAbiLabels(abis: List<AbiLabelNode>, tintAbiLabels: Boolean) {
    abiLabelsFlexLayout.removeAllViews()
    abis.forEach {
      val res = when (it.abi) {
        Constants.ARMV8 -> R.drawable.ic_abi_label_arm64_v8a
        Constants.ARMV7 -> R.drawable.ic_abi_label_armeabi_v7a
        Constants.ARMV5 -> R.drawable.ic_abi_label_armeabi
        Constants.X86_64 -> R.drawable.ic_abi_label_x86_64
        Constants.X86 -> R.drawable.ic_abi_label_x86
        Constants.MIPS64 -> R.drawable.ic_abi_label_mips64
        Constants.MIPS -> R.drawable.ic_abi_label_mips
        Constants.RISCV64 -> R.drawable.ic_abi_label_riscv64
        Constants.RISCV32 -> R.drawable.ic_abi_label_riscv32
        Constants.MULTI_ARCH -> R.drawable.ic_abi_label_multi_arch
        else -> throw IllegalArgumentException("wrong abi label")
      }
      val view = ImageView(context).also { v ->
        v.layoutParams = MarginLayoutParams(42.dp, 28.dp).apply {
          marginEnd = 4.dp
          bottomMargin = 4.dp
        }
        v.scaleType = ImageView.ScaleType.CENTER_CROP
        v.setImageResource(res)
        v.contentDescription = it.contentDescription
        v.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        // Keep the description on the badge instead of a focusable scrolling ancestor.
        ViewCompat.setScreenReaderFocusable(v, true)
        v.alpha = if (it.active) 1f else 0.5f
        it.action?.let { action ->
          v.setOnClickListener { action.invoke() }
        }
        if (tintAbiLabels) {
          if (it.is64Bit) {
            v.drawable.setTint(context.getColorByAttr(androidx.appcompat.R.attr.colorPrimary))
          } else {
            v.drawable.setTint(context.getColorByAttr(com.google.android.material.R.attr.colorTertiary))
          }
        } else {
          v.drawable.setTint(context.getColorByAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
        }
      }
      abiLabelsFlexLayout.addView(view)
    }
  }

  private val abiLabelsFlexLayout = FlexboxLayout(context).apply {
    layoutParams = LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT,
      ViewGroup.LayoutParams.WRAP_CONTENT
    ).also {
      it.topMargin = 4.dp
    }
    overScrollMode = OVER_SCROLL_NEVER
    isHorizontalScrollBarEnabled = false
    clipToPadding = false
    clipChildren = false
    flexWrap = FlexWrap.WRAP
    justifyContent = JustifyContent.FLEX_START
    flexDirection = FlexDirection.ROW
    this@DetailsTitleView.addView(this)
  }

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    autoMeasureChildren()
    val textWidth =
      measuredWidth - paddingStart - paddingEnd - iconView.measuredWidth - appNameView.marginStart
    if (appNameView.measuredWidth > textWidth) {
      appNameView.measure(
        textWidth.toExactlyMeasureSpec(),
        appNameView.defaultHeightMeasureSpec(this)
      )
    }
    if (packageNameView.measuredWidth > textWidth) {
      packageNameView.measure(
        textWidth.toExactlyMeasureSpec(),
        packageNameView.defaultHeightMeasureSpec(this)
      )
    }
    if (versionInfoView.measuredWidth > textWidth) {
      versionInfoView.measure(
        textWidth.toExactlyMeasureSpec(),
        versionInfoView.defaultHeightMeasureSpec(this)
      )
    }
    if (extraInfoView.measuredWidth > textWidth) {
      extraInfoView.measure(
        textWidth.toExactlyMeasureSpec(),
        extraInfoView.defaultHeightMeasureSpec(this)
      )
    }
    if (abiLabelsFlexLayout.measuredWidth > textWidth) {
      abiLabelsFlexLayout.measure(
        textWidth.toExactlyMeasureSpec(),
        abiLabelsFlexLayout.defaultHeightMeasureSpec(this)
      )
    }
    val basicInfoTotalHeight =
      appNameView.measuredHeight +
        packageNameView.measuredHeight +
        versionInfoView.measuredHeight +
        extraInfoView.measuredHeight +
        abiLabelsFlexLayout.measuredHeight +
        abiLabelsFlexLayout.marginTop
    setMeasuredDimension(
      measuredWidth,
      paddingTop +
        (basicInfoTotalHeight).coerceAtLeast(iconView.measuredHeight) +
        paddingBottom
    )
  }

  override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
    iconView.layout(paddingStart, paddingTop)
    val appNameXOffset = paddingStart + iconView.measuredWidth + appNameView.marginStart
    appNameView.layout(appNameXOffset, paddingTop)
    packageNameView.layout(appNameXOffset, appNameView.bottom)
    versionInfoView.layout(appNameXOffset, packageNameView.bottom)
    extraInfoView.layout(appNameXOffset, versionInfoView.bottom)
    abiLabelsFlexLayout.layout(appNameXOffset, extraInfoView.bottom + abiLabelsFlexLayout.marginTop)
  }
}

private class ExtraInfoTextView(context: Context) : AppCompatTextView(context) {
  private var copiedOnLongPress = false

  override fun performLongClick(): Boolean = super.performLongClick().also { copiedOnLongPress = it }

  override fun onTouchEvent(event: MotionEvent): Boolean {
    if (event.actionMasked == MotionEvent.ACTION_DOWN) copiedOnLongPress = false
    if (event.actionMasked == MotionEvent.ACTION_UP && copiedOnLongPress && movementMethod != null) {
      // A long press copies the text. End the link gesture without activating the size link.
      val cancel = MotionEvent.obtain(event)
      try {
        cancel.action = MotionEvent.ACTION_CANCEL
        super.onTouchEvent(cancel)
      } finally {
        cancel.recycle()
      }
      (text as? Spannable)?.let(Selection::removeSelection)
      return true
    }
    return super.onTouchEvent(event)
  }
}
