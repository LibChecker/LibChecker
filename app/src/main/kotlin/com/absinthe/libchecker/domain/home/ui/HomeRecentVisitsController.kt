package com.absinthe.libchecker.domain.home.ui

import android.graphics.PointF
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.absinthe.libchecker.R
import com.absinthe.libchecker.databinding.ActivityMainBinding
import com.absinthe.libchecker.domain.home.presentation.RecentVisitsViewModel
import com.absinthe.libchecker.domain.home.ui.view.RecentVisitItem
import com.absinthe.libchecker.domain.home.ui.view.RecentVisitsPopup
import com.absinthe.libchecker.domain.home.ui.view.startRecentVisitDrag
import com.absinthe.libchecker.view.app.FloatingNavigationBar
import com.google.android.material.navigation.NavigationBarView
import java.util.WeakHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

internal class HomeRecentVisitsController(
  private val binding: ActivityMainBinding,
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

  fun bind(navView: NavigationBarView, scope: CoroutineScope) {
    bindRecentVisitsShortcuts(navView)
    navView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
      bindRecentVisitsShortcuts(navView)
    }
    recentVisitsViewModel.items.onEach { lists ->
      popup?.takeIf { it.isShowing }?.let { popup ->
        popup.updateItems(if (popup.libraries) lists?.libraries else lists?.apps)
      }
    }.launchIn(scope)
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
    popup = createRecentVisitsPopup(anchor, libraries).also {
      val lists = recentVisitsViewModel.items.value
      it.show(if (libraries) lists?.libraries else lists?.apps)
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
    this.popup = popup
    val lists = recentVisitsViewModel.items.value
    popup.show(if (libraries) lists?.libraries else lists?.apps)
    return true
  }
}
