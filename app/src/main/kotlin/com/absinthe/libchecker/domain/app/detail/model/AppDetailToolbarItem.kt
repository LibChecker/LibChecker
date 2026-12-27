package com.absinthe.libchecker.domain.app.detail.model

import androidx.annotation.DrawableRes

data class AppDetailToolbarItem(
  val action: AppDetailToolbarAction,
  @DrawableRes val iconRes: Int,
  val label: CharSequence
) {
  val stableId: Long
    get() = action.ordinal.toLong()
}

enum class AppDetailToolbarAction {
  ONLINE_RULE_ANALYSIS,
  COMPARE
}

data class AppDetailToolbarState(
  val baseActionsReady: Boolean = false,
  val onlineRuleAnalysisVisible: Boolean = false,
  val compareVisible: Boolean = false
) {
  val visibleActions: List<AppDetailToolbarAction>
    get() = buildList {
      if (baseActionsReady) {
        if (onlineRuleAnalysisVisible) {
          add(AppDetailToolbarAction.ONLINE_RULE_ANALYSIS)
        }
      }
      if (compareVisible) {
        add(AppDetailToolbarAction.COMPARE)
      }
    }
}
