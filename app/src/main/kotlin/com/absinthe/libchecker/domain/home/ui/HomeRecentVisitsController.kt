package com.absinthe.libchecker.domain.home.ui

import android.graphics.PointF
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.doOnAttach
import androidx.core.view.doOnDetach
import androidx.core.view.doOnPreDraw
import com.absinthe.libchecker.R
import com.absinthe.libchecker.databinding.ActivityMainBinding
import com.absinthe.libchecker.domain.home.presentation.RecentVisitsViewModel
import com.absinthe.libchecker.domain.home.ui.view.RecentVisitsPopup
import com.absinthe.libchecker.domain.home.ui.view.startRecentVisitDrag
import com.absinthe.libchecker.ui.home.RecentVisitItem
import com.absinthe.libchecker.view.app.FloatingNavigationBar
import com.google.android.material.navigation.NavigationBarView
import java.util.WeakHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

internal class HomeRecentVisitsController(
  private val binding: ActivityMainBinding,
  private val scope: CoroutineScope,
  private val recentVisitsViewModel: RecentVisitsViewModel,
  private val revealNavigation: () -> Unit,
  private val openRecentVisit: (RecentVisitItem) -> Unit
) {
  var popup: RecentVisitsPopup? = null
    private set

  fun dismiss() {
    popup?.dismissImmediately()
    popup = null
  }

  fun bind(navView: NavigationBarView) {
    // Prime once for the first long press. Hidden popups do no work on subsequent resumes.
    for (libraries in listOf(false, true)) {
      scope.launch { recentVisitsViewModel.items(libraries).filterNotNull().first() }
    }
    bindRecentVisitsShortcuts(navView)
    navView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
      bindRecentVisitsShortcuts(navView)
    }
  }

  private val boundRecentVisitTabs = WeakHashMap<View, Unit>()

  fun bindRecentVisitsShortcuts(navView: NavigationBarView) {
    for (index in 0 until navView.menu.size()) {
      val id = navView.menu.getItem(index).itemId
      val tab = navView.findViewById<View>(id) ?: continue
      // Material can restore the title tooltip when it rebinds an existing tab.
      if (tab.tooltipText != null) tab.tooltipText = null
      if (boundRecentVisitTabs.put(tab, Unit) != null) continue
      if (id == R.id.navigation_app_list || id == R.id.navigation_classify) {
        val libraries = id == R.id.navigation_classify
        tab.setOnLongClickListener {
          (navView as? FloatingNavigationBar)?.suppressDragUntilRelease()
          showRecentVisits(tab, libraries)
          true
        }
        ViewCompat.replaceAccessibilityAction(
          tab,
          AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_LONG_CLICK,
          tab.context.getString(if (libraries) R.string.recent_libraries else R.string.recent_apps)
        ) { _, _ ->
          showRecentVisits(tab, libraries)
          true
        }
      }
    }
  }

  private fun showRecentVisits(anchor: View, libraries: Boolean) {
    if (popup?.isShowing == true) return
    show(createRecentVisitsPopup(anchor, libraries))
  }

  private fun show(window: RecentVisitsPopup) {
    popup = window
    val items = recentVisitsViewModel.items(window.libraries)
    val cached = items.value
    window.show(cached)
    window.contentView.doOnAttach { view ->
      fun observe() {
        if (!view.isAttachedToWindow) return
        val observation = items
          .onEach { group -> if (group !== cached) window.updateItems(group) }
          .launchIn(scope)
        view.doOnDetach { observation.cancel() }
      }
      // Submit the cached rows for the first frame before a refresh can rebuild the popup.
      if (cached == null) observe() else view.doOnPreDraw { view.post { observe() } }
    }
  }

  private fun createRecentVisitsPopup(anchor: View, libraries: Boolean) = RecentVisitsPopup(
    binding.root,
    binding.navView,
    anchor,
    libraries,
    openRecentVisit,
    recentVisitsViewModel::pin,
    { recentVisitsViewModel.remove(it.visit) }
  )

  fun pinListItem(source: View, touch: PointF?, item: RecentVisitItem): Boolean {
    if (popup?.isShowing == true) return false
    val libraries = item.visit.isLibrary
    val anchor = binding.navView.findViewById<View>(if (libraries) R.id.navigation_classify else R.id.navigation_app_list) ?: return false
    revealNavigation()
    val popup = createRecentVisitsPopup(anchor, libraries)
    if (touch != null) {
      val token = popup.prepareDrag(item, source, touch)
      if (!startRecentVisitDrag(source, item, token, popup::finishDrag) { x, y -> popup.updateDragLocation(source, x, y) }) return false
    } else {
      // TalkBack's labelled action offers the same operation without a spatial gesture.
      recentVisitsViewModel.pin(item)
    }
    show(popup)
    return true
  }
}
