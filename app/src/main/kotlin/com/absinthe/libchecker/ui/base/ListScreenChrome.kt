package com.absinthe.libchecker.ui.base

import android.content.Context
import android.content.res.Configuration
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

internal object ListScreenChrome {
  fun layoutManager(context: Context, configuration: Configuration): RecyclerView.LayoutManager = when (configuration.orientation) {
    Configuration.ORIENTATION_PORTRAIT -> LinearLayoutManager(context)
    Configuration.ORIENTATION_LANDSCAPE -> LandscapeListLayoutManager()
    else -> error("Unsupported list orientation: ${configuration.orientation}")
  }

  fun shouldRevealNavigationAfterScrollbarScroll(
    hasSeenScrollbarScroll: Boolean,
    isSearchTextClearOnce: Boolean,
    dx: Int,
    dy: Int,
    lastVisibleItemPosition: Int,
    itemCount: Int,
    isFragmentVisible: Boolean
  ): Boolean = hasSeenScrollbarScroll &&
    dx == 0 &&
    dy == 0 &&
    isFragmentVisible &&
    !isSearchTextClearOnce &&
    lastVisibleItemPosition < itemCount - 1
}
