package com.absinthe.libchecker.domain.settings.ui

import androidx.fragment.app.Fragment
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.absinthe.libchecker.ui.base.IAppBarContainer
import rikka.widget.borderview.BorderRecyclerView
import rikka.widget.borderview.BorderView

internal fun Fragment.bindSettingsListAppBar(list: BorderRecyclerView) {
  val appBar = activity as? IAppBarContainer ?: return
  viewLifecycleOwner.lifecycle.addObserver(object : DefaultLifecycleObserver {
    override fun onResume(owner: LifecycleOwner) {
      appBar.setLiftOnScrollTargetView(list)
      appBar.scheduleAppbarLiftingStatus(!list.borderViewDelegate.isShowingTopBorder)
      list.borderVisibilityChangedListener = BorderView.OnBorderVisibilityChangedListener { top, _, _, _ ->
        appBar.scheduleAppbarLiftingStatus(!top)
      }
    }

    override fun onPause(owner: LifecycleOwner) {
      list.borderVisibilityChangedListener = null
    }
  })
}
