package com.absinthe.libchecker.domain.app.detail.ui.view

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RotateDrawable
import android.transition.TransitionManager
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import androidx.annotation.StringRes
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import com.absinthe.libchecker.R
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.getResourceIdByAttr
import com.absinthe.libchecker.view.app.BottomSheetScaffoldView
import com.google.android.material.R as MaterialR
import com.google.android.material.button.MaterialButton
import com.google.android.material.motion.MotionUtils
import com.google.android.material.transition.platform.MaterialFadeThrough

class AppInformationSheetView(
  context: Context,
  onSelect: (Int) -> Unit,
  onBack: () -> Unit,
  private val onHeightAnimation: (Boolean) -> Unit
) : BottomSheetScaffoldView(context) {
  private val sectionIcons = mapOf(
    R.string.lib_detail_app_props_title to R.drawable.ic_app_prop,
    R.string.language_resources to R.drawable.ic_language,
    R.string.string_bundled_fonts to R.drawable.ic_feature_bundled_fonts
  )
  private val arrowRotation = RotateDrawable().apply {
    drawable = context.getDrawable(R.drawable.ic_arrow_drop_down)
    fromDegrees = 0f
    toDegrees = 180f
  }
  private val dropdownArrow = LayerDrawable(arrayOf(arrowRotation)).apply {
    // The triangle starts 7dp inside its 24dp viewport. Bring its ink closer to the text.
    setLayerInsetRelative(0, -4.dp, 0, 4.dp, 0)
  }
  private val sectionTitle = MaterialButton(context, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
    id = R.id.app_information_section
    minHeight = 48.dp
    shapeAppearance = shapeAppearance.defaultShape
    setTextAppearance(context.getResourceIdByAttr(MaterialR.attr.textAppearanceTitleLarge))
    setTextColor(context.getColorByAttr(MaterialR.attr.colorOnSurface))
    compoundDrawablePadding = 4.dp
    setPaddingRelative(12.dp, paddingTop, 12.dp, paddingBottom)
    ViewCompat.setAccessibilityHeading(this, true)
  }
  private val sectionMenu = AppInformationSectionMenu(sectionTitle, sectionIcons, onSelect).apply {
    setOnDismissListener { arrowRotation.level = 0 }
  }
  private val content = FrameLayout(context)
  private var currentTitle = R.string.lib_detail_app_props_title
  private val currentSection get() = if (currentTitle == R.string.xml_detail) R.string.lib_detail_app_props_title else currentTitle
  private val xmlBar = Toolbar(context).apply {
    setTitle(R.string.xml_detail)
    setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
    navigationContentDescription = context.getString(R.string.bundle_navigate_up, context.getString(R.string.lib_detail_app_props_title))
    setNavigationOnClickListener { onBack() }
    isVisible = false
  }
  private val heightAnimator = ValueAnimator().apply {
    duration = MotionUtils.resolveThemeDuration(context, MaterialR.attr.motionDurationMedium2, 300).toLong()
    interpolator = FastOutSlowInInterpolator()
    addUpdateListener { requestLayout() }
  }
  private var targetHeight = 0

  init {
    setPadding(0, 12.dp, 0, 0)
    sectionTitle.setOnClickListener {
      sectionMenu.showCentered(width)
      arrowRotation.level = 10000
    }
    header.title.isInvisible = true
    removeView(header)
    addView(
      FrameLayout(context).apply {
        addView(header, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(
          sectionTitle,
          FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER_HORIZONTAL).apply {
            topMargin = 12.dp
            bottomMargin = 4.dp
          }
        )
      },
      LayoutParams(MATCH_PARENT, WRAP_CONTENT)
    )
    addView(xmlBar, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    addView(content, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
  }

  internal fun setBundledFontsAvailable(available: Boolean) {
    sectionMenu.setBundledFontsAvailable(available, width)
  }

  fun showPage(@StringRes title: Int, body: View, loading: Boolean = false) {
    val xml = title == R.string.xml_detail
    val previous = content.getChildAt(0)
    val animate = previous != null && title != currentTitle && isLaidOut && ValueAnimator.areAnimatorsEnabled()
    // Keep the header in place while the next page loads.
    content.minimumHeight = if (loading) content.height else 0
    xmlBar.isVisible = xml
    currentTitle = title
    sectionMenu.selectedSection = currentSection
    sectionTitle.setText(currentSection)
    sectionTitle.setCompoundDrawablesRelativeWithIntrinsicBounds(context.getDrawable(sectionIcons.getValue(currentSection)), null, dropdownArrow, null)
    TransitionManager.endTransitions(content)
    if (animate) {
      TransitionManager.beginDelayedTransition(
        content,
        MaterialFadeThrough().apply {
          duration = heightAnimator.duration
          addTarget(previous)
          addTarget(body)
        }
      )
    }
    content.removeAllViews()
    content.addView(body, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    ViewCompat.setAccessibilityPaneTitle(this, context.getString(title))
  }

  fun contentReady(body: View) {
    if (content.getChildAt(0) === body) content.minimumHeight = 0
  }

  override fun onAttachedToWindow() {
    super.onAttachedToWindow()
    // This view animates its real height; the sheet behavior should only follow its measured size.
    onHeightAnimation(true)
  }

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    val natural = measuredHeight
    if (!isLaidOut || measuredWidth != width || MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY || !ValueAnimator.areAnimatorsEnabled()) {
      heightAnimator.cancel()
      targetHeight = natural
      return
    }
    if (targetHeight != natural) {
      heightAnimator.cancel()
      targetHeight = natural
      if (height != natural) {
        heightAnimator.setIntValues(height, natural)
        heightAnimator.start()
      }
    }
    if (heightAnimator.isRunning) {
      val frame = resolveSize(heightAnimator.animatedValue as Int, heightMeasureSpec)
      super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(frame, MeasureSpec.EXACTLY))
    }
  }

  override fun onDetachedFromWindow() {
    sectionMenu.dismiss()
    TransitionManager.endTransitions(content)
    heightAnimator.cancel()
    super.onDetachedFromWindow()
  }
}
