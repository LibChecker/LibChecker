package com.absinthe.libchecker.domain.settings.ui

import androidx.fragment.app.Fragment
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.absinthe.libchecker.ui.base.IAppBarContainer
import com.absinthe.libchecker.ui.base.IListController
import com.absinthe.libchecker.ui.base.IListControllerHost
import rikka.widget.borderview.BorderRecyclerView
import rikka.widget.borderview.BorderView

internal fun Fragment.bindSettingsListAppBar(list: BorderRecyclerView) {
  val appBar = activity as? IAppBarContainer ?: return
  val host = activity as? IListControllerHost ?: return
  val controller = object : IListController {
    override fun getBorderViewDelegate() = list.borderViewDelegate
    override fun getSuitableLayoutManager() = list.layoutManager
    override fun isAllowRefreshing() = false
    override fun onReturnTop() = Unit
  }
  viewLifecycleOwner.lifecycle.addObserver(object : DefaultLifecycleObserver {
    override fun onResume(owner: LifecycleOwner) {
      host.setListController(controller)
      appBar.setLiftOnScrollTargetView(list)
      appBar.scheduleAppbarLiftingStatus(!list.borderViewDelegate.isShowingTopBorder)
      list.borderVisibilityChangedListener = BorderView.OnBorderVisibilityChangedListener { top, _, _, _ ->
        if (host.isCurrentListController(controller)) appBar.scheduleAppbarLiftingStatus(!top)
      }
    }

    override fun onPause(owner: LifecycleOwner) {
      list.borderVisibilityChangedListener = null
      host.clearListController(controller)
    }
  })
}
