package com.absinthe.libchecker.domain.app.detail.ui

import android.view.ViewGroup
import com.absinthe.libchecker.domain.app.detail.model.ProcessBarAction
import com.absinthe.libchecker.domain.app.detail.model.ProcessBarRenderState
import com.absinthe.libchecker.domain.app.detail.ui.view.ProcessBarView

class DetailProcessBarController(
  private val container: ViewGroup,
  private val onProcessFilterChanged: (String?) -> Unit
) {
  private var processBarView: ProcessBarView? = null
  private var renderState = ProcessBarRenderState()

  fun render(state: ProcessBarRenderState) {
    if (state == renderState) {
      return
    }
    renderState = state
    if (state.items.isEmpty()) {
      processBarView?.let {
        if (it.parent != null) {
          (it.parent as? ViewGroup)?.removeView(it)
        }
      }
      processBarView = null
      return
    }
    val view = processBarView ?: ProcessBarView(container.context).also {
      it.layoutParams = ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
      )
      container.addView(it)
      processBarView = it
    }
    view.bind(state, ::onAction)
  }

  private fun onAction(action: ProcessBarAction) {
    when (action) {
      is ProcessBarAction.ProcessSelectionChanged -> {
        onProcessFilterChanged(action.process)
      }
    }
  }
}
