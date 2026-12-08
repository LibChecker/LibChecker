package com.absinthe.libchecker.domain.app.detail.ui.controller

import android.graphics.Outline
import android.view.View
import android.view.ViewOutlineProvider
import androidx.annotation.StringRes
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.STATIC
import com.absinthe.libchecker.domain.app.detail.ui.DetailTabSpec
import com.absinthe.libchecker.domain.app.detail.ui.impl.DetailListFragment
import com.absinthe.libchecker.domain.app.detail.ui.impl.NativeAnalysisFragment
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator

class DetailTabController(
  private val activity: FragmentActivity,
  private val viewPager: ViewPager2,
  private val tabLayout: TabLayout,
  private val onTabSelected: (Int, Int) -> Unit,
  private val onProcessTooltipTextChanged: (Int) -> Unit
) {

  private var state = DetailTabSpec()
  private var tabLayoutMediator: TabLayoutMediator? = null
  private var pageChangeCallback: ViewPager2.OnPageChangeCallback? = null

  private var updatingTabs = false
  private val tabOutline = object : ViewOutlineProvider() {
    override fun getOutline(view: View, outline: Outline) {
      outline.setRoundRect(0, 0, view.width, view.height, view.height / 2f)
    }
  }

  fun setup(
    packageName: String,
    session: Int,
    tabSpec: DetailTabSpec
  ) {
    reset()
    state = tabSpec

    viewPager.adapter = object : FragmentStateAdapter(activity) {
      override fun getItemCount(): Int {
        return state.items.size
      }

      override fun createFragment(position: Int): Fragment {
        val tab = state.items[position]
        val page = if (tab.type == NATIVE) {
          NativeAnalysisFragment.newInstance(packageName)
        } else {
          DetailListFragment.newInstance(packageName, tab.type, tab.ability)
        }
        return page.also { it.pagerSession = session }
      }

      override fun getItemId(position: Int): Long {
        return (state.itemAt(position)?.type ?: NATIVE).toLong()
      }

      override fun containsItem(itemId: Long): Boolean {
        return state.items.any { it.type.toLong() == itemId }
      }
    }
    pageChangeCallback = object : ViewPager2.OnPageChangeCallback() {
      override fun onPageSelected(position: Int) {
        super.onPageSelected(position)
        onProcessTooltipTextChanged(getProcessTooltipTextRes(position))
      }
    }.also { viewPager.registerOnPageChangeCallback(it) }

    tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
      override fun onTabSelected(tab: TabLayout.Tab) {
        if (updatingTabs || tabLayoutMediator == null) return
        val type = state.itemAt(tab.position)?.type ?: return
        onTabSelected(session, type)
      }

      override fun onTabUnselected(tab: TabLayout.Tab?) {}

      override fun onTabReselected(tab: TabLayout.Tab) = onTabSelected(tab)
    })

    // TabLayout dispatches in reverse order. Let the mediator start scrolling before selection renders.
    tabLayoutMediator =
      TabLayoutMediator(tabLayout, viewPager, true, true) { tab, position ->
        tab.text = state.itemAt(position)?.title
        tab.view.outlineProvider = tabOutline
        tab.view.clipToOutline = true
      }.also { it.attach() }
  }

  fun render(selectedType: Int?, hasStatic: Boolean, staticTitle: () -> CharSequence) {
    // The mediator temporarily selects by position while rebuilding tabs after insertion.
    updatingTabs = true
    try {
      if (hasStatic && STATIC !in state.types) {
        state = state.withStaticLibraryTab(staticTitle())
        viewPager.adapter?.notifyItemInserted(state.types.indexOf(STATIC))
      }
      val position = state.types.indexOf(selectedType)
      if (position >= 0 && viewPager.currentItem != position) viewPager.setCurrentItem(position, false)
      if (position >= 0 && tabLayout.selectedTabPosition != position) tabLayout.getTabAt(position)?.select()
    } finally {
      updatingTabs = false
    }
  }

  fun reset() {
    tabLayoutMediator?.detach()
    tabLayoutMediator = null
    pageChangeCallback?.let { viewPager.unregisterOnPageChangeCallback(it) }
    pageChangeCallback = null
    viewPager.adapter = null
    tabLayout.clearOnTabSelectedListeners()
    tabLayout.removeAllTabs()
    state = DetailTabSpec()
  }

  @StringRes
  private fun getProcessTooltipTextRes(position: Int): Int {
    return if (state.itemAt(position)?.type == NATIVE) {
      R.string.menu_split
    } else {
      R.string.menu_process
    }
  }
}
