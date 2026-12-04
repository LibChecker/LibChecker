package com.absinthe.libchecker.domain.home.ui

import android.util.TypedValue
import android.view.View
import android.view.ViewTreeObserver
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.RecyclerView
import com.absinthe.libchecker.databinding.ActivityMainBinding
import com.absinthe.libchecker.view.app.BlurCoordinatorLayout
import java.util.WeakHashMap

private data class RecyclerViewScreenAnchor(
  val recyclerView: RecyclerView,
  val adapterPosition: Int,
  val screenTop: Int
)

internal class HomeAppBarController(
  private val binding: ActivityMainBinding,
  private val backdrop: () -> BlurCoordinatorLayout?
) {
  private val blurContainer get() = backdrop()
  private val initialListTopPaddings = WeakHashMap<View, Int>()
  private var appbarScrollTarget: RecyclerView? = null
  private var appbarReturnTopRunning = false
  private val appbarLocation = IntArray(2)
  private val appbarScrollTargetLocation = IntArray(2)
  private var pendingAnchorRestoreObserver: ViewTreeObserver? = null
  private var pendingAnchorRestoreListener: ViewTreeObserver.OnPreDrawListener? = null
  private val appbarScrollListener = object : RecyclerView.OnScrollListener() {
    override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
      updateAppbarContentUnderlap()
    }
  }

  init {
    binding.appbar.addOnLayoutChangeListener { appbar, _, _, _, _, _, _, _, _ ->
      applyHomeListTopPaddings(appbar.bottom)
    }
  }

  fun dispose() {
    appbarScrollTarget?.removeOnScrollListener(appbarScrollListener)
    appbarScrollTarget = null
    cancelPendingAnchorRestore()
  }

  fun prepareBlurTransition(): (Boolean) -> Unit {
    val scrollAnchor = captureAppbarScrollAnchor()
    val appbarInset = resolveCurrentAppbarInset()
    return { progressiveBlurActive ->
      applyHomeListTopPaddings(appbarInset)
      restoreAppbarScrollAnchorAfterLayout(scrollAnchor, progressiveBlurActive)
    }
  }

  fun setAppbarReturnTopRunning(running: Boolean) {
    appbarReturnTopRunning = running
    binding.appbar.isLiftOnScroll = !running && blurContainer?.blurEnabled != true
    updateAppbarContentUnderlap()
  }

  fun setLiftOnScrollTargetView(targetView: View) {
    binding.appbar.setLiftOnScrollTargetView(targetView)
    val recyclerView = targetView as? RecyclerView
    if (appbarScrollTarget !== recyclerView) {
      appbarScrollTarget?.removeOnScrollListener(appbarScrollListener)
      appbarScrollTarget = recyclerView
      recyclerView?.addOnScrollListener(appbarScrollListener)
    }
    targetView.doOnLayout { updateAppbarContentUnderlap() }
    updateAppbarContentUnderlap()
  }

  fun updateAppbarContentUnderlap(isLiftedHint: Boolean = false) {
    val contentUnderlaps = !appbarReturnTopRunning && (isLiftedHint || isListItemUnderAppbar())
    blurContainer?.setAppbarContentUnderlap(contentUnderlaps)
    if (blurContainer?.blurEnabled != true) {
      binding.appbar.isLifted = contentUnderlaps
    }
  }

  private fun captureAppbarScrollAnchor(): RecyclerViewScreenAnchor? {
    val recyclerView = appbarScrollTarget ?: return null
    val anchorView = recyclerView.findTopmostChild() ?: return null
    val adapterPosition = recyclerView.getChildAdapterPosition(anchorView)
    if (adapterPosition == RecyclerView.NO_POSITION) return null
    val recyclerLocation = IntArray(2)
    recyclerView.getLocationOnScreen(recyclerLocation)
    val anchorScreenTop = recyclerLocation[1] + anchorView.top
    return RecyclerViewScreenAnchor(
      recyclerView = recyclerView,
      adapterPosition = adapterPosition,
      screenTop = anchorScreenTop
    )
  }

  private fun restoreAppbarScrollAnchorAfterLayout(
    anchor: RecyclerViewScreenAnchor?,
    progressiveBlurActive: Boolean
  ) {
    cancelPendingAnchorRestore()
    if (anchor == null) return
    val recyclerView = anchor.recyclerView
    val observer = recyclerView.viewTreeObserver
    val rootLocation = IntArray(2)
    binding.root.getLocationOnScreen(rootLocation)
    binding.appbar.getLocationOnScreen(appbarLocation)
    val expectedRecyclerScreenTop = expectedAppbarScrollTargetScreenTop(
      rootScreenTop = rootLocation[1],
      appbarScreenTop = appbarLocation[1],
      appbarHeight = binding.appbar.height,
      progressiveBlurActive = progressiveBlurActive
    )
    var remainingSettleAttempts = MAX_APPBAR_LAYOUT_SETTLE_PREDRAWS
    val listener = object : ViewTreeObserver.OnPreDrawListener {
      override fun onPreDraw(): Boolean {
        val recyclerLocation = IntArray(2)
        recyclerView.getLocationOnScreen(recyclerLocation)
        if (
          recyclerLocation[1] != expectedRecyclerScreenTop &&
          remainingSettleAttempts > 0
        ) {
          remainingSettleAttempts--
          binding.viewpager.requestLayout()
          recyclerView.postInvalidateOnAnimation()
          return false
        }
        cancelPendingAnchorRestore()
        val anchorView = recyclerView.layoutManager
          ?.findViewByPosition(anchor.adapterPosition)
          ?: return true
        val currentScreenTop = recyclerLocation[1] + anchorView.top
        val correction = recyclerAnchorScrollCorrection(
          previousScreenTop = anchor.screenTop,
          currentScreenTop = currentScreenTop
        )
        if (correction != 0) {
          recyclerView.scrollBy(0, correction)
        }
        updateAppbarContentUnderlap()
        return true
      }
    }
    pendingAnchorRestoreObserver = observer
    pendingAnchorRestoreListener = listener
    observer.addOnPreDrawListener(listener)
  }

  private fun cancelPendingAnchorRestore() {
    val observer = pendingAnchorRestoreObserver
    val listener = pendingAnchorRestoreListener
    if (observer?.isAlive == true && listener != null) {
      observer.removeOnPreDrawListener(listener)
    }
    pendingAnchorRestoreObserver = null
    pendingAnchorRestoreListener = null
  }

  fun isListItemUnderAppbar(): Boolean {
    val recyclerView = appbarScrollTarget ?: return false
    if (recyclerView.canScrollVertically(-1)) return true
    // Without blur, the scrolling behavior keeps content below the appbar. A newly attached
    // page can still report pre-layout screen coordinates while ViewPager2 switches fragments.
    if (blurContainer?.blurEnabled != true) return false
    val firstListItem = recyclerView.findTopmostChild() ?: return false
    binding.appbar.getLocationOnScreen(appbarLocation)
    recyclerView.getLocationOnScreen(appbarScrollTargetLocation)
    val appbarBottom = appbarLocation[1] + binding.appbar.height
    return isListItemUnderAppbar(
      appbarBottom = appbarBottom,
      firstListItemTop = appbarScrollTargetLocation[1] + firstListItem.top
    )
  }

  fun prepareAppbarContentInset(targetView: View) {
    val initialPaddingTop = initialListTopPaddings.getOrPut(targetView) {
      targetView.paddingTop
    }
    applyHomeListTopPadding(
      targetView = targetView,
      initialPaddingTop = initialPaddingTop,
      appbarBottom = resolveCurrentAppbarInset()
    )
  }

  private fun applyHomeListTopPaddings(appbarBottom: Int) {
    initialListTopPaddings.entries.toList().forEach { (targetView, initialPaddingTop) ->
      applyHomeListTopPadding(
        targetView = targetView,
        initialPaddingTop = initialPaddingTop,
        appbarBottom = appbarBottom
      )
    }
  }

  private fun applyHomeListTopPadding(
    targetView: View,
    initialPaddingTop: Int,
    appbarBottom: Int
  ) {
    val progressiveBlurActive = blurContainer?.blurEnabled == true
    val targetPaddingTop = calculateHomeListTopPadding(
      initialPaddingTop = initialPaddingTop,
      appbarBottom = appbarBottom,
      progressiveBlurActive = progressiveBlurActive
    )
    if (targetView.paddingTop == targetPaddingTop) return
    targetView.updatePadding(top = targetPaddingTop)
  }

  private fun resolveActionBarHeight(): Int {
    val typedValue = TypedValue()
    if (!binding.root.context.theme.resolveAttribute(androidx.appcompat.R.attr.actionBarSize, typedValue, true)) {
      return 0
    }
    return TypedValue.complexToDimensionPixelSize(typedValue.data, binding.root.resources.displayMetrics)
  }

  private fun resolveCurrentAppbarInset(): Int {
    return resolveHomeListAppbarInset(
      appbarBottom = binding.appbar.bottom,
      actionBarHeight = resolveActionBarHeight(),
      systemBarTopInset = ViewCompat.getRootWindowInsets(binding.root)
        ?.getInsets(WindowInsetsCompat.Type.systemBars())
        ?.top ?: 0
    )
  }
}

internal fun calculateHomeListTopPadding(
  initialPaddingTop: Int,
  appbarBottom: Int,
  progressiveBlurActive: Boolean
): Int {
  return initialPaddingTop + if (progressiveBlurActive) appbarBottom.coerceAtLeast(0) else 0
}

internal fun resolveHomeListAppbarInset(
  appbarBottom: Int,
  actionBarHeight: Int,
  systemBarTopInset: Int
): Int {
  return if (appbarBottom > 0) {
    appbarBottom
  } else {
    actionBarHeight.coerceAtLeast(0) + systemBarTopInset.coerceAtLeast(0)
  }
}

internal fun isListItemUnderAppbar(appbarBottom: Int, firstListItemTop: Int?): Boolean {
  return appbarBottom > 0 && firstListItemTop != null && firstListItemTop < appbarBottom
}

internal fun recyclerAnchorScrollCorrection(
  previousScreenTop: Int,
  currentScreenTop: Int
): Int = currentScreenTop - previousScreenTop

internal fun expectedAppbarScrollTargetScreenTop(
  rootScreenTop: Int,
  appbarScreenTop: Int,
  appbarHeight: Int,
  progressiveBlurActive: Boolean
): Int {
  return if (progressiveBlurActive) {
    rootScreenTop
  } else {
    appbarScreenTop + appbarHeight.coerceAtLeast(0)
  }
}

private const val MAX_APPBAR_LAYOUT_SETTLE_PREDRAWS = 4

private fun RecyclerView.findTopmostChild(): View? {
  var topmostChild: View? = null
  for (index in 0 until childCount) {
    val child = getChildAt(index)
    if (topmostChild == null || child.top < topmostChild.top) {
      topmostChild = child
    }
  }
  return topmostChild
}
