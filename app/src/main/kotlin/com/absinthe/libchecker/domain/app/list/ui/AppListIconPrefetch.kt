package com.absinthe.libchecker.domain.app.list.ui

import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.app.list.AndroidAppListIcon
import com.absinthe.libchecker.domain.app.list.model.AppListRenderState
import com.absinthe.libchecker.domain.app.list.usecase.APP_LIST_PREFETCH_ITEMS
import com.absinthe.libchecker.domain.app.list.usecase.ExecuteAppIconPrefetchUseCase
import com.absinthe.libchecker.ui.adapter.AppAdapter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest

internal suspend fun RecyclerView.prefetchAdjacentAppIcons(
  adapter: AppAdapter,
  executeAppIconPrefetch: ExecuteAppIconPrefetchUseCase,
  prepareViewport: suspend (IntRange) -> AppListRenderState?
) {
  val positions = MutableStateFlow<Pair<IntRange, IntProgression>?>(null)
  val listener = object : RecyclerView.OnScrollListener() {
    private var previousFirst = RecyclerView.NO_POSITION
    private var spans = IntArray(0)

    override fun onScrolled(view: RecyclerView, dx: Int, dy: Int) {
      val first: Int
      val last: Int
      when (val manager = view.layoutManager) {
        is LinearLayoutManager -> {
          first = manager.findFirstVisibleItemPosition()
          last = manager.findLastVisibleItemPosition()
        }

        is StaggeredGridLayoutManager -> {
          if (spans.size != manager.spanCount) spans = IntArray(manager.spanCount)
          manager.findFirstVisibleItemPositions(spans)
          first = spans.minOrNull() ?: return
          manager.findLastVisibleItemPositions(spans)
          last = spans.maxOrNull() ?: return
        }

        else -> return
      }
      if (first !in adapter.data.indices || last < first) {
        positions.value = null
        previousFirst = RecyclerView.NO_POSITION
        return
      }
      // Fast-scroller jumps can notify with dy == 0 after the layout changes.
      val direction = if (dy == 0 && previousFirst >= 0) first.compareTo(previousFirst) else dy
      previousFirst = first
      val visible = first..minOf(last, adapter.data.lastIndex)
      val adjacent = when {
        direction > 0 -> last + 1..minOf(last + APP_LIST_PREFETCH_ITEMS, adapter.data.lastIndex)
        direction < 0 -> first - 1 downTo maxOf(first - APP_LIST_PREFETCH_ITEMS, 0)
        positions.value?.first == visible -> return
        else -> IntRange.EMPTY
      }
      positions.value = visible to adjacent
    }
  }

  addOnScrollListener(listener)
  try {
    listener.onScrolled(this, 0, 0)
    positions.collectLatest { ranges ->
      val (visible, window) = ranges ?: return@collectLatest
      val rows = prepareViewport(visible) ?: return@collectLatest
      if (window.isEmpty()) return@collectLatest
      val size = resources.getDimensionPixelSize(R.dimen.app_icon_size)
      val loader = SingletonImageLoader.get(context)
      val requests = window.mapNotNull { position ->
        val item = adapter.data.getOrNull(position) ?: return@mapNotNull null
        val icon = rows.iconFor(item.packageName) as? AndroidAppListIcon ?: return@mapNotNull null
        val key = icon.key.forDisplay(context, size)
        key to { builder: ImageRequest.Builder ->
          builder.data(icon.packageInfo).size(size)
          Unit
        }
      }
      executeAppIconPrefetch(context, loader, requests)
    }
  } finally {
    removeOnScrollListener(listener)
  }
}
