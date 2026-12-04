package com.absinthe.libchecker.ui.base

import android.animation.ObjectAnimator
import android.graphics.Color
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.ImageView
import androidx.appcompat.widget.SearchView
import androidx.core.animation.doOnEnd
import androidx.core.view.HapticFeedbackConstantsCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import com.absinthe.libchecker.R

internal class ListSearchDelegate(
  private val page: BaseListControllerFragment<*>,
  private val onQuery: (String) -> Unit
) : SearchView.OnQueryTextListener {
  private var item: MenuItem? = null
  private var searchFeedbackAnimator: ObjectAnimator? = null
  private var emptySearchQuery: String? = null
  val expanded get() = item?.isActionViewExpanded == true

  fun bind(menu: Menu, query: String, toolbarExpanded: Boolean, ready: Boolean, suppressIme: Boolean) {
    unbind()
    val state = initialListSearchState(query, toolbarExpanded)
    val search = SearchView(page.requireContext()).apply {
      setIconifiedByDefault(false)
      queryHint = page.getText(R.string.search_hint)
      isQueryRefinementEnabled = true
      findViewById<View>(androidx.appcompat.R.id.search_plate).setBackgroundColor(Color.TRANSPARENT)
    }
    val target = menu.findItem(R.id.search)
    item = target
    target.setShowAsAction(MenuItem.SHOW_AS_ACTION_COLLAPSE_ACTION_VIEW or MenuItem.SHOW_AS_ACTION_IF_ROOM)
    target.actionView = search
    if (state.shouldExpand) target.expandActionView()
    target.isVisible = ready
    // Expansion clears the field. Restore before listening so commands never replay.
    search.setQuery(state.query, false)
    search.setOnQueryTextListener(this)
    if (shouldSuppressImeAfterSearchRestore(suppressIme, state.shouldExpand)) {
      search.clearFocus()
      search.post {
        if (item !== target || !expanded || !page.isResumed) return@post
        search.clearFocus()
        val window = page.requireActivity().window
        WindowInsetsControllerCompat(window, window.decorView).hide(WindowInsetsCompat.Type.ime())
      }
    }
  }

  fun setVisible(visible: Boolean) {
    item?.isVisible = visible
  }

  override fun onQueryTextSubmit(query: String?) = false

  override fun onQueryTextChange(newText: String?): Boolean {
    if (shouldHandleListSearchQueryChange(page.viewLifecycleOwnerLiveData.value?.lifecycle?.currentState)) {
      onQuery(newText.orEmpty())
    }
    return false
  }

  fun cancelFeedback() {
    searchFeedbackAnimator?.cancel()
  }

  fun unbind() {
    (item?.actionView as? SearchView)?.setOnQueryTextListener(null)
    item = null
    cancelFeedback()
    emptySearchQuery = null
  }

  fun onSearchResultsApplied(query: String, isEmpty: Boolean) {
    val searchItem = item ?: return
    val searchView = searchItem.actionView as? SearchView ?: return
    if (!page.isResumed || searchView.query.toString() != query) return
    if (query.isBlank() || !isEmpty) {
      emptySearchQuery = null
      searchFeedbackAnimator?.cancel()
      return
    }
    if (!searchItem.isActionViewExpanded || !searchView.hasFocus() || emptySearchQuery == query) return
    val icon = searchView.findViewById<ImageView>(androidx.appcompat.R.id.search_mag_icon)
    if (!icon.isShown) return
    val bounds = icon.drawable?.bounds ?: return
    emptySearchQuery = query
    searchFeedbackAnimator?.cancel()
    // The AppCompat search vector's handle ends at (19.75, 19.75) in its 24x24 viewport.
    val handleTip = floatArrayOf(bounds.left + bounds.width() * 19.75f / 24f, bounds.top + bounds.height() * 19.75f / 24f)
    icon.imageMatrix.mapPoints(handleTip)
    icon.pivotX = icon.paddingLeft + handleTip[0]
    icon.pivotY = icon.paddingTop + handleTip[1]
    searchFeedbackAnimator = ObjectAnimator.ofFloat(
      icon,
      View.ROTATION,
      0f, -10f, 10f, -6f, 6f, -3f, 3f, 0f
    ).apply {
      duration = 420L
      interpolator = LinearInterpolator()
      doOnEnd {
        icon.rotation = 0f
        searchFeedbackAnimator = null
      }
    }
    searchFeedbackAnimator?.start()
    ViewCompat.performHapticFeedback(icon, HapticFeedbackConstantsCompat.REJECT)
  }
}

internal data class InitialListSearchState(
  val query: String,
  val shouldExpand: Boolean
)

internal fun initialListSearchState(
  retainedQuery: String,
  toolbarExpanded: Boolean
): InitialListSearchState {
  return InitialListSearchState(
    query = retainedQuery,
    shouldExpand = retainedQuery.isNotEmpty() || toolbarExpanded
  )
}

internal fun shouldHandleListSearchQueryChange(
  lifecycleState: Lifecycle.State?
): Boolean {
  return lifecycleState?.isAtLeast(Lifecycle.State.RESUMED) == true
}

internal fun shouldSuppressImeAfterSearchRestore(
  suppressImeOnNextSearchRestore: Boolean,
  shouldExpand: Boolean
): Boolean {
  return suppressImeOnNextSearchRestore && shouldExpand
}
