package com.absinthe.libchecker.ui.base

import android.animation.ValueAnimator
import android.view.View
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.absinthe.libchecker.domain.home.ui.INavViewContainer
import com.absinthe.libchecker.ui.animator.createReturnTopAnimator
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.zhanghai.android.fastscroll.FastScrollerBuilder
import rikka.widget.borderview.BorderRecyclerView
import rikka.widget.borderview.BorderView

internal class ListScreenDelegate(
  private val page: BaseListControllerFragment<*>,
  private val list: BorderRecyclerView
) : RecyclerView.OnScrollListener() {
  private val appbar get() = page.activity as? IAppBarContainer
  private val border get() = list.borderViewDelegate
  private var returnTopAnimator: ValueAnimator? = null
  private var onScrollbarScrolled: (() -> Unit)? = null
  private var revealJob: Job? = null
  private var seenScroll = false
  var searchCleared = false

  init {
    list.addOnScrollListener(this)
    list.borderVisibilityChangedListener = BorderView.OnBorderVisibilityChangedListener { top, _, _, _ ->
      if (page.isResumed) appbar?.scheduleAppbarLiftingStatus(!top)
    }
  }

  fun installFastScroll(onScrolled: () -> Unit) {
    FastScrollerBuilder(list).useMd2Style().build()
    onScrollbarScrolled = onScrolled
  }

  fun show(target: View?) {
    appbar?.scheduleAppbarLiftingStatus(!border.isShowingTopBorder)
    appbar?.setLiftOnScrollTargetView(target ?: list)
  }

  fun hide() {
    cancelReturnTop()
    revealJob?.cancel()
    seenScroll = false
    searchCleared = false
  }

  fun dispose() {
    hide()
    list.removeOnScrollListener(this)
    list.borderVisibilityChangedListener = null
  }

  fun animateReturnTop(): Boolean {
    if (returnTopAnimator != null) return true
    if (!list.canScrollVertically(-1)) return false
    val host = appbar
    host?.setAppbarReturnTopRunning(true)
    returnTopAnimator = list.createReturnTopAnimator {
      returnTopAnimator = null
      host?.setAppbarReturnTopRunning(false)
    }
    returnTopAnimator?.start()
    return true
  }

  fun cancelReturnTop() {
    returnTopAnimator?.cancel()
  }

  override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
    if (newState == RecyclerView.SCROLL_STATE_DRAGGING) cancelReturnTop()
  }

  override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
    val scrolled = onScrollbarScrolled ?: return
    if (dx != 0 || dy != 0) {
      searchCleared = false
      return
    }
    if (!searchCleared) scrolled()
    if (!seenScroll) {
      seenScroll = true
      return
    }
    revealJob?.cancel()
    if (
      ListScreenChrome.shouldRevealNavigationAfterScrollbarScroll(
        seenScroll,
        searchCleared,
        dx,
        dy,
        list.layoutManager.lastVisibleItemPosition(),
        list.adapter?.itemCount ?: 0,
        page.isResumed
      )
    ) {
      revealJob = page.viewLifecycleOwner.lifecycleScope.launch {
        delay(400)
        if (page.isResumed) (page.activity as? INavViewContainer)?.showNavigationView()
      }
    }
    searchCleared = false
  }

  private fun RecyclerView.LayoutManager?.lastVisibleItemPosition(): Int {
    return when (this) {
      is LinearLayoutManager -> findLastVisibleItemPosition()
      is StaggeredGridLayoutManager -> findLastVisibleItemPositions(null).maxOrNull() ?: 0
      else -> 0
    }
  }
}
