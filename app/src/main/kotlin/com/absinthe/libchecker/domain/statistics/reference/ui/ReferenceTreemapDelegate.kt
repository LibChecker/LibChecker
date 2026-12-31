package com.absinthe.libchecker.domain.statistics.reference.ui

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.LifecycleOwner
import com.absinthe.libchecker.R
import com.absinthe.libchecker.databinding.FragmentLibReferenceBinding
import com.absinthe.libchecker.domain.statistics.reference.presentation.LibReferenceUiState
import com.absinthe.libchecker.ui.home.StatisticsHost
import com.absinthe.libchecker.utils.extensions.dp

internal class ReferenceTreemapDelegate(
  private val binding: FragmentLibReferenceBinding,
  private val activity: FragmentActivity,
  owner: LifecycleOwner,
  private val active: () -> Boolean,
  private val showHint: () -> Unit
) {
  private val insetBounds = Rect()
  private val contentLocation = IntArray(2)
  private val chromeLocation = IntArray(2)
  private var animatedTreemapInsets: WindowInsetsCompat? = null
  private val treemapInsetsListener = ViewTreeObserver.OnPreDrawListener {
    if (active()) {
      updateTreemapInsets()
      showHint()
    }
    true
  }
  private var treemapInsetsObserver: ViewTreeObserver? = null
  private val treemapAttachListener = object : View.OnAttachStateChangeListener {
    override fun onViewAttachedToWindow(v: View) {
      removeTreemapInsetsListener()
      treemapInsetsObserver = v.viewTreeObserver.also { it.addOnPreDrawListener(treemapInsetsListener) }
    }

    override fun onViewDetachedFromWindow(v: View) {
      removeTreemapInsetsListener()
    }
  }

  private fun removeTreemapInsetsListener() {
    treemapInsetsObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(treemapInsetsListener)
    treemapInsetsObserver = null
  }

  init {
    binding.apply {
      (activity as? StatisticsHost)?.observeKeyboardInsets(
        owner,
        frame = { insets ->
          animatedTreemapInsets = insets
          if (active()) updateTreemapInsets()
        },
        end = {
          if (active()) {
            updateTreemapInsets()
            val currentRoot = root
            currentRoot.doOnPreDraw {
              if (active()) treemap.reflowForViewport()
            }
            currentRoot.postInvalidateOnAnimation()
          }
        }
      )
      root.addOnAttachStateChangeListener(treemapAttachListener)
      if (root.isAttachedToWindow) treemapAttachListener.onViewAttachedToWindow(root)
    }
  }

  fun render(state: LibReferenceUiState.Rows, animate: Boolean) {
    binding.treemap.isVisible = true
    binding.treemapEmpty.isVisible = state.references.isEmpty()
    binding.treemap.submitReferences(state.references, animate, aggregateSmallReferences = state.aggregateSmallReferences)
  }

  fun dispose() {
    binding.root.removeOnAttachStateChangeListener(treemapAttachListener)
    removeTreemapInsetsListener()
    binding.treemap.onReferenceClick = {}
  }

  private fun updateTreemapInsets() {
    val resources = binding.root.resources
    val container = binding.treemapContainer
    if (container.width == 0 || container.height == 0) return
    val decor = activity.window.decorView as? ViewGroup ?: return
    if (container.rootView !== decor) return

    // Insets follow layout bounds, not the page/nav translation used during tab transitions.
    fun layoutLocation(view: View, result: IntArray) {
      insetBounds.setEmpty()
      decor.offsetDescendantRectToMyCoords(view, insetBounds)
      result[0] = insetBounds.left
      result[1] = insetBounds.top
    }
    val insets = (animatedTreemapInsets ?: ViewCompat.getRootWindowInsets(container))
      ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
    layoutLocation(container, contentLocation)
    layoutLocation(decor, chromeLocation)
    var left = ((insets?.left ?: 0) + chromeLocation[0] - contentLocation[0]).coerceAtLeast(0)
    var top = ((insets?.top ?: 0) + chromeLocation[1] - contentLocation[1]).coerceAtLeast(0)
    var right = (contentLocation[0] + container.width - chromeLocation[0] - decor.width + (insets?.right ?: 0)).coerceAtLeast(0)
    var bottom = (contentLocation[1] + container.height - chromeLocation[1] - decor.height + (insets?.bottom ?: 0)).coerceAtLeast(0)
    activity.findViewById<View>(R.id.appbar)?.takeIf { it.isShown }?.let { appbar ->
      layoutLocation(appbar, chromeLocation)
      top = maxOf(top, chromeLocation[1] + appbar.height - contentLocation[1])
    }
    activity.findViewById<View>(R.id.nav_view)?.takeIf { it.isShown }?.let { nav ->
      layoutLocation(nav, chromeLocation)
      if (nav.width > nav.height) {
        chromeLocation[1] += (activity as? StatisticsHost)?.keyboardNavigationOffset?.toInt() ?: 0
        bottom = maxOf(bottom, contentLocation[1] + container.height - chromeLocation[1])
      } else if (chromeLocation[0] < contentLocation[0] + container.width / 2) {
        left = maxOf(left, chromeLocation[0] + nav.width - contentLocation[0])
      } else {
        right = maxOf(right, contentLocation[0] + container.width - chromeLocation[0])
      }
    }
    val gap = 3.dp
    // Cells already inset their painted bounds by half the 3dp gutter.
    val horizontalGap = (resources.getDimension(R.dimen.main_list_horizontal_padding) - 1.5f * resources.displayMetrics.density).toInt().coerceAtLeast(0)
    left = (left + horizontalGap).coerceIn(0, container.width)
    right = (right + horizontalGap).coerceIn(0, container.width - left)
    top = (top + gap).coerceIn(0, container.height)
    bottom = (bottom + horizontalGap).coerceIn(0, container.height - top)
    if (container.paddingLeft != left || container.paddingTop != top || container.paddingRight != right || container.paddingBottom != bottom) {
      container.updatePadding(left = left, top = top, right = right, bottom = bottom)
    }
  }
}
