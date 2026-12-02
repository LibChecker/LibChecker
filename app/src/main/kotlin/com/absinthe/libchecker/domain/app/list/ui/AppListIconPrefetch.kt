package com.absinthe.libchecker.domain.app.list.ui

import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.app.list.ui.adapter.AppAdapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

private const val PREFETCH_ITEMS = 4

internal suspend fun RecyclerView.prefetchAdjacentAppIcons(adapter: AppAdapter) {
  val positions = MutableStateFlow<IntProgression>(IntRange.EMPTY)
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
      if (first < 0 || last < 0) {
        positions.value = IntRange.EMPTY
        previousFirst = RecyclerView.NO_POSITION
        return
      }
      // Fast-scroller jumps can notify with dy == 0 after the layout changes.
      val direction = if (dy == 0 && previousFirst >= 0) first.compareTo(previousFirst) else dy
      previousFirst = first
      if (direction > 0) {
        positions.value = last + 1..minOf(last + PREFETCH_ITEMS, adapter.data.lastIndex)
      } else if (direction < 0) {
        positions.value = first - 1 downTo maxOf(first - PREFETCH_ITEMS, 0)
      }
    }
  }

  addOnScrollListener(listener)
  try {
    listener.onScrolled(this, 0, 0)
    positions.collectLatest { window ->
      if (window.isEmpty()) return@collectLatest
      val size = resources.getDimensionPixelSize(R.dimen.app_icon_size)
      val loader = SingletonImageLoader.get(context)
      for (position in window) {
        val icon = adapter.iconAt(position) ?: continue
        val key = icon.key.forDisplay(context, size)
        if (loader.memoryCache?.get(MemoryCache.Key(key)) != null) continue
        // The view can appear while the next package icon is loading. Never queue up
        // old windows or launch several background package-resource reads at once.
        withContext(Dispatchers.IO) {
          loader.execute(
            ImageRequest.Builder(context)
              .data(icon.packageInfo)
              .memoryCacheKey(key)
              .size(size)
              .build()
          )
        }
      }
    }
  } finally {
    removeOnScrollListener(listener)
  }
}
