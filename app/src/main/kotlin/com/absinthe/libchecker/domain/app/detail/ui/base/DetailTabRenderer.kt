package com.absinthe.libchecker.domain.app.detail.ui.base

import android.view.Gravity
import android.widget.FrameLayout
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.app.detail.model.LibStringRenderState
import com.absinthe.libchecker.domain.app.detail.navigation.DetailLocationRequest
import com.absinthe.libchecker.domain.app.detail.navigation.DetailScrollAnchor
import com.absinthe.libchecker.domain.app.detail.presentation.DetailTabUiState
import com.absinthe.libchecker.domain.app.detail.ui.adapter.LibStringAdapter
import com.absinthe.libchecker.utils.extensions.addPaddingTop
import com.absinthe.libchecker.utils.extensions.doOnMainThreadIdle
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.view.app.EmptyListView

internal class DetailTabRenderer(
  private val list: RecyclerView,
  val adapter: LibStringAdapter,
  private var state: LibStringRenderState,
  private val completeLocation: (DetailLocationRequest, Boolean) -> Boolean,
  private val savedAnchor: () -> DetailScrollAnchor?,
  private val saveAnchor: (DetailScrollAnchor?) -> Unit,
  private val canNavigate: () -> Boolean,
  private val collapseAppBar: () -> Unit
) {
  private var pending: DetailLocationRequest? = null
  private var highlighted: String? = null
  private var submission = 0L
  private var displayed: DetailTabUiState? = null
  private var committed = false
  private var hasDivider = false
  private val divider by lazy {
    DividerItemDecoration(list.context, DividerItemDecoration.VERTICAL).apply {
      drawable?.mutate()?.let {
        it.alpha = (it.alpha * 0.5f).toInt()
        setDrawable(it)
      }
    }
  }
  private val emptyView = EmptyListView(list.context).apply {
    layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL)
    addPaddingTop(96.dp)
    text.setText(R.string.loading)
  }

  private var restoreAnchor = true
  private val scrollListener = object : RecyclerView.OnScrollListener() {
    override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
      if (newState == RecyclerView.SCROLL_STATE_DRAGGING) restoreAnchor = false
      if (newState == RecyclerView.SCROLL_STATE_IDLE) rememberPosition()
    }

    override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
      if (list.scrollState == RecyclerView.SCROLL_STATE_IDLE) rememberPosition()
    }
  }

  private fun rememberPosition() {
    if (restoreAnchor || !committed || displayed?.ready != true || !canNavigate()) return
    val layout = list.layoutManager ?: return
    val child = layout.getChildAt(0) ?: return
    val index = list.getChildAdapterPosition(child) - headerOffset
    val row = adapter.data.getOrNull(index)
    val offset = layout.getDecoratedTop(child) - list.paddingTop
    saveAnchor(if (row == null || (index == 0 && offset >= 0)) null else DetailScrollAnchor(row.item.name, offset))
  }

  init {
    adapter.animationEnable = false
    adapter.stateView = emptyView
    adapter.isStateViewEnable = true
    adapter.bind(state)
    list.addOnScrollListener(scrollListener)
    list.adapter = adapter
  }

  fun dispose() {
    submission++
    displayed = null
    committed = false
    if (hasDivider) list.removeItemDecoration(divider)
    list.removeOnScrollListener(scrollListener)
    list.adapter = null
  }

  fun setDisplayOptions(options: Int) {
    state = state.copy(itemDisplayOptions = options)
    adapter.bind(state, refreshItems = true)
  }

  private fun isCurrent(generation: Long) = generation == submission && displayed?.isCurrent() == true

  fun render(page: DetailTabUiState) {
    if (!page.isCurrent()) return
    if (displayed === page && committed) {
      navigateIfReady()
      return
    }
    displayed = page
    committed = false
    val generation = ++submission
    if (page.rows.isNotEmpty()) adapter.preloadRuleChipIcons(page.rows)
    // The adapter defers submissions during layout. Only the latest commit may touch this view.
    adapter.setDiffNewData(page.rows) {
      if (!isCurrent(generation)) return@setDiffNewData
      val showDivider = page.rows.isNotEmpty()
      if (showDivider != hasDivider) {
        if (showDivider) list.addItemDecoration(divider) else list.removeItemDecoration(divider)
        hasDivider = showDivider
      }
      if (!showDivider) emptyView.text.setText(page.emptyMessage)
      state = state.copy(highlightText = page.filter.query, processMode = page.filter.processMode, processColors = page.colors)
      adapter.bind(state, refreshItems = !adapter.componentPage)
      updateHighlight()
      committed = true
      navigateIfReady()
    }
  }

  private val headerOffset get() = if (adapter.hasHeaderLayout()) 1 else 0

  private fun positionOf(component: String?): Int {
    if (component == null) return RecyclerView.NO_POSITION
    val index = adapter.data.indexOfFirst { it.item.name == component }
    return if (index < 0) RecyclerView.NO_POSITION else index + headerOffset
  }

  private fun updateHighlight() {
    val previous = state.highlightPosition
    val next = positionOf(highlighted)
    if (previous == next) return
    state = state.copy(highlightPosition = next)
    adapter.bind(state)
    // The adapter binds absolute positions, but notifications use local row indices.
    for (position in intArrayOf(previous, next)) {
      val index = position - headerOffset
      if (index in adapter.data.indices) adapter.notifyItemChanged(index)
    }
  }

  fun renderLocation(request: DetailLocationRequest?, highlight: String?) {
    pending = request
    highlighted = highlight
    if (committed) updateHighlight()
    navigateIfReady()
  }

  fun navigateIfReady() {
    if (!committed || displayed?.ready != true) return
    if (restoreAnchor && savedAnchor() == null) restoreAnchor = false
    val request = pending
    if (request == null && !restoreAnchor) return
    val generation = submission
    doOnMainThreadIdle {
      if (!isCurrent(generation) || !canNavigate() || pending !== request) return@doOnMainThreadIdle
      val restore = restoreAnchor
      restoreAnchor = false
      if (request == null) {
        if (!restore) return@doOnMainThreadIdle
        val anchor = savedAnchor() ?: return@doOnMainThreadIdle
        val position = positionOf(anchor.name)
        if (position >= 0) scrollTo(position, anchor.offset) else saveAnchor(null)
        return@doOnMainThreadIdle
      }
      val position = positionOf(request.name)
      if (!completeLocation(request, position >= 0) || position < 0) return@doOnMainThreadIdle
      collapseAppBar()
      scrollTo(position, list.height / 4)
    }
  }

  private fun scrollTo(position: Int, offset: Int) {
    when (val layout = list.layoutManager) {
      is LinearLayoutManager -> layout.scrollToPositionWithOffset(position, offset)
      is StaggeredGridLayoutManager -> layout.scrollToPositionWithOffset(position, offset)
      else -> list.scrollToPosition(position)
    }
  }
}
