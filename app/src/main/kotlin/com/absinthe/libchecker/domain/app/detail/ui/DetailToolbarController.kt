package com.absinthe.libchecker.domain.app.detail.ui

import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.app.detail.model.AppDetailToolbarAction
import com.absinthe.libchecker.domain.app.detail.model.AppDetailToolbarItem
import com.absinthe.libchecker.domain.app.detail.model.AppDetailToolbarState
import com.absinthe.libchecker.domain.app.detail.ui.adapter.AppDetailToolbarAdapter

class DetailToolbarController(
  private val toolbarView: RecyclerView,
  private val onOnlineRuleAnalysisClick: () -> Unit
) {

  private val adapter = AppDetailToolbarAdapter(::onActionClick)
  private var state = AppDetailToolbarState()
  private var onHarmonyToggle: (() -> Unit)? = null
  private var onCompareClick: (() -> Unit)? = null

  init {
    toolbarView.apply {
      adapter = this@DetailToolbarController.adapter
      layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
      itemAnimator = null
    }
  }

  fun setupBaseActions(
    onlineRuleAnalysisVisible: Boolean,
    showHarmonyToggle: Boolean,
    onHarmonyToggle: () -> Unit
  ) {
    this.onHarmonyToggle = onHarmonyToggle
    updateState {
      it.copy(
        baseActionsReady = true,
        onlineRuleAnalysisVisible = onlineRuleAnalysisVisible,
        harmonyToggleVisible = showHarmonyToggle
      )
    }
  }

  fun addCompareAction(onCompareClick: () -> Unit) {
    this.onCompareClick = onCompareClick
    updateState { it.copy(compareVisible = true) }
  }

  fun setOnlineRuleAnalysisVisible(visible: Boolean) {
    updateState { it.copy(onlineRuleAnalysisVisible = visible) }
  }

  fun reset() {
    onHarmonyToggle = null
    onCompareClick = null
    bindState(AppDetailToolbarState())
  }

  private fun updateState(
    transform: (AppDetailToolbarState) -> AppDetailToolbarState
  ) {
    bindState(transform(state))
  }

  private fun bindState(newState: AppDetailToolbarState) {
    if (newState == state) return
    state = newState
    adapter.setList(state.visibleActions.map(::createItem))
  }

  private fun onActionClick(action: AppDetailToolbarAction) {
    when (action) {
      AppDetailToolbarAction.ONLINE_RULE_ANALYSIS -> onOnlineRuleAnalysisClick()
      AppDetailToolbarAction.HARMONY_TOGGLE -> onHarmonyToggle?.invoke()
      AppDetailToolbarAction.COMPARE -> onCompareClick?.invoke()
    }
  }

  private fun createItem(action: AppDetailToolbarAction): AppDetailToolbarItem {
    val (iconRes, label) = when (action) {
      AppDetailToolbarAction.ONLINE_RULE_ANALYSIS ->
        R.drawable.ic_cloud_rules to toolbarView.context.getString(R.string.app_detail_online_rules_action)

      AppDetailToolbarAction.HARMONY_TOGGLE -> R.drawable.ic_harmonyos_logo to toolbarView.context.getString(R.string.ability)

      AppDetailToolbarAction.COMPARE -> R.drawable.ic_difference_two_tone to toolbarView.context.getString(R.string.compare_with_current)
    }
    return AppDetailToolbarItem(
      action = action,
      iconRes = iconRes,
      label = label
    )
  }
}
