package com.absinthe.libchecker.domain.home.ui

import android.animation.ValueAnimator
import android.graphics.Outline
import android.graphics.Path
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import androidx.core.animation.addListener
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.core.view.doOnNextLayout
import androidx.core.view.updatePadding
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import com.absinthe.libchecker.R
import com.absinthe.libchecker.constant.GlobalValues
import com.absinthe.libchecker.databinding.ActivityMainBinding
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.view.app.BlurCoordinatorLayout
import com.absinthe.libchecker.view.app.FLOATING_NAV_CORNER_SMOOTHING
import com.absinthe.libchecker.view.app.FloatingNavigationBar
import com.absinthe.libchecker.view.drawable.G2PillDrawable
import com.absinthe.libchecker.view.drawable.setConvexPathOrFallback
import com.absinthe.libchecker.view.drawable.setG2Shape
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.motion.MotionUtils
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.navigationrail.NavigationRailView
import kotlin.math.roundToInt

internal class HomeFloatingNavigationController(
  private val binding: ActivityMainBinding,
  private val backdrop: () -> BlurCoordinatorLayout?,
  private val refreshIme: () -> Unit,
  private val updateUnderlap: () -> Unit
) {
  private val blurContainer get() = backdrop()
  private val resources get() = binding.root.resources
  private var navPillDrawable: G2PillDrawable? = null
  private var originalNavBackground: Drawable? = null
  private var floatingNavBarAnimator: ValueAnimator? = null
  private var floatingNavProgress: Float = 0f
  var floatingNavEnabled = GlobalValues.isFloatingNavBar
    private set
  private var systemBarBottomInset: Int = 0
  private var originalLabelVisibilityMode: Int = NavigationBarView.LABEL_VISIBILITY_AUTO

  fun dispose() {
    floatingNavBarAnimator?.cancel()
  }

  fun prepareBlurChange(enabled: Boolean, container: BlurCoordinatorLayout) {
    if (enabled) {
      container.setFloatingNavProgress(floatingNavProgress)
    } else {
      (binding.navView as? NavigationBarView)?.let { navView ->
        navView.background = if (floatingNavProgress > 0f) navPillDrawable else originalNavBackground
      }
    }
  }

  fun restoreAfterBlur() {
    (binding.navView as? NavigationBarView)?.let { navView ->
      reconcileNavigationBackground(navView)
      val density = resources.displayMetrics.density
      navView.elevation = (3f - 2f * floatingNavProgress) * density
    }
  }

  fun setFloatingNavBarEnabled(enabled: Boolean) {
    floatingNavEnabled = enabled
    val navView = binding.navView as? NavigationBarView ?: return
    (navView as? FloatingNavigationBar)?.isFloating = enabled
    val targetProgress = if (enabled) 1f else 0f
    if (floatingNavProgress == targetProgress && floatingNavBarAnimator == null) return

    floatingNavBarAnimator?.cancel()
    if (enabled && !isNavigationBackgroundManagedByBlur(navView) && navView.background !== navPillDrawable) {
      navPillDrawable?.setAlpha(255)
      navView.background = navPillDrawable
    }
    val startProgress = floatingNavProgress
    val duration = MotionUtils.resolveThemeDuration(
      binding.root.context,
      com.google.android.material.R.attr.motionDurationLong2,
      500
    ).toLong()
    val interpolator = MotionUtils.resolveThemeInterpolator(
      binding.root.context,
      com.google.android.material.R.attr.motionEasingEmphasizedInterpolator,
      FastOutSlowInInterpolator()
    )

    var cancelled = false
    floatingNavBarAnimator = ValueAnimator.ofFloat(startProgress, targetProgress).apply {
      this.duration = duration
      this.interpolator = interpolator
      addUpdateListener { animator ->
        val progress = animator.animatedValue as Float
        applyFloatingNavProgress(navView, progress)
      }
      addListener(
        onEnd = {
          if (!cancelled) {
            floatingNavBarAnimator = null
            reconcileNavigationBackground(navView)
            navView.doOnLayout { updateUnderlap() }
          }
        },
        onCancel = {
          cancelled = true
          floatingNavBarAnimator = null
        }
      )
      start()
    }
  }

  private fun isNavigationBackgroundManagedByBlur(navView: NavigationBarView): Boolean = navView is BottomNavigationView && blurContainer?.blurEnabled == true

  private fun reconcileNavigationBackground(navView: NavigationBarView) {
    if (isNavigationBackgroundManagedByBlur(navView)) return
    val background = if (floatingNavProgress > 0f || floatingNavEnabled) navPillDrawable else originalNavBackground
    background?.alpha = 255
    navView.background = background
  }

  fun initFloatingNavBar(navView: NavigationBarView) {
    when (navView) {
      is BottomNavigationView -> fixBottomNavigationViewInsets(navView)
      is NavigationRailView -> fixNavigationRailInsets(navView)
    }
    originalLabelVisibilityMode = navView.labelVisibilityMode
    originalNavBackground = navView.background
    navPillDrawable = G2PillDrawable(
      fillColor = binding.root.context.getColorByAttr(com.google.android.material.R.attr.colorSurfaceContainer),
      cornerSmoothing = if (navView is BottomNavigationView) FLOATING_NAV_CORNER_SMOOTHING else null
    )
    val attachedOutlineProvider = navView.outlineProvider
    navView.outlineProvider = object : ViewOutlineProvider() {
      private val path = Path()

      @Suppress("DEPRECATION")
      override fun getOutline(view: View, outline: Outline) {
        if (view is BottomNavigationView && floatingNavProgress > 0f) {
          val radius = view.height / 2f * floatingNavProgress
          path.setG2Shape(0f, 0f, view.width.toFloat(), view.height.toFloat(), radius, cornerSmoothing = FLOATING_NAV_CORNER_SMOOTHING)
          setConvexPathOrFallback(
            setConvexPath = { outline.setConvexPath(path) },
            setFallback = { outline.setRoundRect(0, 0, view.width, view.height, radius) }
          )
          outline.alpha = 1f
        } else {
          attachedOutlineProvider?.getOutline(view, outline)
        }
      }
    }
    if (floatingNavEnabled) {
      navView.background = navPillDrawable
    }
    (navView as? FloatingNavigationBar)?.let {
      it.setSelectedIndex(binding.viewpager.currentItem, animate = false)
      it.isFloating = floatingNavEnabled
    }
    val targetProgress = if (floatingNavEnabled) 1f else 0f
    if (floatingNavEnabled && !navView.isLaidOut) {
      applyFloatingNavProgress(navView, 0f)
      navView.doOnLayout {
        navView.post {
          navView.doOnNextLayout { applyFloatingNavProgress(navView, targetProgress) }
        }
      }
    } else {
      applyFloatingNavProgress(navView, targetProgress)
      if (navView !is BottomNavigationView) {
        navView.doOnLayout { applyFloatingNavProgress(navView, targetProgress) }
      }
    }
  }

  private fun applyFloatingNavProgress(view: NavigationBarView, progress: Float) {
    floatingNavProgress = progress
    (view as? FloatingNavigationBar)?.setFloatingProgress(progress)

    val targetLabelVisibility = if (progress > 0.5f) {
      NavigationBarView.LABEL_VISIBILITY_UNLABELED
    } else {
      originalLabelVisibilityMode
    }
    if (view.labelVisibilityMode != targetLabelVisibility) {
      view.labelVisibilityMode = targetLabelVisibility
    }

    val maxHorizontalMargin = resources.getDimensionPixelSize(R.dimen.floating_nav_bar_margin_horizontal)
    val density = resources.displayMetrics.density
    val normalElevation = 3f * density
    val floatingElevation = 1f * density
    val lp = view.layoutParams as? ViewGroup.MarginLayoutParams

    if (view is BottomNavigationView) {
      ViewCompat.getRootWindowInsets(view)?.let {
        systemBarBottomInset = it.getInsets(WindowInsetsCompat.Type.systemBars()).bottom.coerceAtLeast(0)
      }
      val geometry = calculateFloatingNavGeometry(
        progress = progress,
        maxHorizontalMargin = maxHorizontalMargin,
        systemBarBottomInset = systemBarBottomInset,
        extraBottomSpacing = (8 * density).roundToInt()
      )
      if (lp != null) {
        lp.leftMargin = geometry.horizontalMargin
        lp.rightMargin = geometry.horizontalMargin
        lp.bottomMargin = geometry.bottomMargin
      }
      view.updatePadding(bottom = geometry.bottomPadding)
    } else if (view is NavigationRailView && lp != null) {
      val clampedProgress = progress.coerceIn(0f, 1f)
      val margin = (maxHorizontalMargin * clampedProgress).roundToInt()
      val normalWidth = resources.getDimensionPixelSize(
        com.google.android.material.R.dimen.m3expressive_nav_rail_min_width
      )
      val floatingWidth = resources.getDimensionPixelSize(R.dimen.floating_nav_rail_width)
      val parentHeight = (view.parent as? View)?.height ?: 0
      val insets = ViewCompat.getRootWindowInsets(view)?.getInsets(
        WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
      )
      val startInset = if (view.layoutDirection == View.LAYOUT_DIRECTION_RTL) insets?.right else insets?.left
      val attachedInset = ((startInset ?: 0) * (1f - clampedProgress)).roundToInt()
      lp.marginStart = margin + (startInset ?: 0) - attachedInset
      lp.topMargin = margin
      lp.bottomMargin = margin
      lp.width = normalWidth + ((floatingWidth - normalWidth) * clampedProgress).roundToInt() + attachedInset
      val container = blurContainer ?: binding.container
      container.setPaddingRelative(
        lp.marginStart + lp.width,
        container.paddingTop,
        container.paddingEnd,
        container.paddingBottom
      )
      if (parentHeight > 0) {
        val itemHeight = floatingNavigationRailItemHeight(view)
        val itemSpacing = resources.getDimensionPixelSize(
          com.google.android.material.R.dimen.m3expressive_nav_rail_item_spacing
        )
        val floatingHeight = calculateFloatingNavigationRailHeight(
          itemCount = view.menu.size(),
          itemHeight = itemHeight,
          itemSpacing = itemSpacing,
          railWidth = floatingWidth,
          maxHeight = parentHeight - maxHorizontalMargin * 2
        )
        lp.height = parentHeight + ((floatingHeight - parentHeight) * clampedProgress).roundToInt()
      }
      view.minimumWidth = 0
      insets?.let { insets ->
        applyNavigationRailPadding(view, insets, clampedProgress)
      }
      view.layoutParams = lp
    }
    view.requestLayout()

    val outlineAttrColor = binding.root.context.getColorByAttr(com.google.android.material.R.attr.colorOutline)
    val strokeColorInt = (outlineAttrColor and 0x00FFFFFF) or
      (((0x40 * progress).roundToInt()) shl 24)

    navPillDrawable?.setStroke(density * progress, strokeColorInt)
    navPillDrawable?.setCornerProgress(progress)
    view.invalidateOutline()
    if (OsUtils.atLeastP()) {
      val shadowColor = (0x66 * progress).roundToInt() shl 24
      view.outlineAmbientShadowColor = shadowColor
      view.outlineSpotShadowColor = shadowColor
    }

    if (!isNavigationBackgroundManagedByBlur(view)) {
      view.elevation = normalElevation + (floatingElevation - normalElevation) * progress
    }
    blurContainer?.setFloatingNavProgress(progress)
    refreshIme()
  }

  /**
   * 覆盖掉 BottomNavigationView 内部的 OnApplyWindowInsetsListener 并避免其被软键盘顶起来
   * @see BottomNavigationView.applyWindowInsets
   */
  private fun fixBottomNavigationViewInsets(view: BottomNavigationView) {
    ViewCompat.setOnApplyWindowInsetsListener(view) { _, windowInsets ->
      // 这里不直接使用 windowInsets.getInsets(WindowInsetsCompat.Type.navigationBars())
      // 因为它的结果可能受到 insets 传播链上层某环节的影响，出现了错误的 navigationBarsInsets
      // 使用 WindowInsetsCompat.Type.systemBars() 以适配如 HyperOS Freeform 之类的奇怪的东西
      val navigationBarsInsets =
        ViewCompat.getRootWindowInsets(view)!!.getInsets(WindowInsetsCompat.Type.systemBars())
      systemBarBottomInset = navigationBarsInsets.bottom
      applyFloatingNavProgress(view, floatingNavProgress)
      windowInsets
    }
  }

  private fun fixNavigationRailInsets(view: NavigationRailView) {
    ViewCompat.setOnApplyWindowInsetsListener(view) { _, windowInsets ->
      applyFloatingNavProgress(view, floatingNavProgress)
      windowInsets
    }
    view.requestApplyInsets()
  }

  private fun applyNavigationRailPadding(
    view: NavigationRailView,
    insets: androidx.core.graphics.Insets,
    progress: Float
  ) {
    val floatingProgress = progress.coerceIn(0f, 1f)
    val attachedProgress = 1f - floatingProgress
    val contentMarginTop = resources.getDimensionPixelSize(
      com.google.android.material.R.dimen.m3expressive_nav_rail_content_margin_top
    )
    val floatingWidth = resources.getDimensionPixelSize(R.dimen.floating_nav_rail_width)
    val floatingContentPadding = ((floatingWidth - floatingNavigationRailItemHeight(view)) / 2).coerceAtLeast(0)
    view.updatePadding(
      left = if (view.layoutDirection == View.LAYOUT_DIRECTION_RTL) 0 else (insets.left * attachedProgress).roundToInt(),
      right = if (view.layoutDirection == View.LAYOUT_DIRECTION_RTL) (insets.right * attachedProgress).roundToInt() else 0,
      top = (
        (insets.top + contentMarginTop) * attachedProgress +
          floatingContentPadding * floatingProgress
        ).roundToInt(),
      bottom = (
        insets.bottom * attachedProgress +
          floatingContentPadding * floatingProgress
        ).roundToInt()
    )
  }

  private fun floatingNavigationRailItemHeight(view: NavigationRailView): Int {
    val minimumHeight = resources.getDimensionPixelSize(
      com.google.android.material.R.dimen.m3expressive_nav_rail_item_min_height
    )
    return maxOf(minimumHeight, view.itemActiveIndicatorWidth + view.itemPaddingTop + view.itemPaddingBottom)
  }
}

internal data class FloatingNavGeometry(
  val horizontalMargin: Int,
  val bottomMargin: Int,
  val bottomPadding: Int
)

internal fun calculateFloatingNavGeometry(
  progress: Float,
  maxHorizontalMargin: Int,
  systemBarBottomInset: Int,
  extraBottomSpacing: Int
): FloatingNavGeometry {
  val clampedProgress = progress.coerceIn(0f, 1f)
  val hMargin = (maxHorizontalMargin * clampedProgress).roundToInt()
  val inset = systemBarBottomInset.coerceAtLeast(0)
  val bMargin = ((maxOf(inset, maxHorizontalMargin) + extraBottomSpacing) * clampedProgress).roundToInt()
  val bPadding = inset - (inset * clampedProgress).roundToInt()
  return FloatingNavGeometry(
    horizontalMargin = hMargin,
    bottomMargin = bMargin,
    bottomPadding = bPadding
  )
}

internal fun calculateFloatingNavigationRailHeight(
  itemCount: Int,
  itemHeight: Int,
  itemSpacing: Int,
  railWidth: Int,
  maxHeight: Int
): Int {
  val count = itemCount.coerceAtLeast(0)
  val endPadding = ((railWidth - itemHeight) / 2).coerceAtLeast(0)
  val contentHeight = itemHeight * count + itemSpacing * (count - 1).coerceAtLeast(0) + endPadding * 2
  return minOf(contentHeight, maxHeight.coerceAtLeast(0))
}
