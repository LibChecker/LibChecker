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
  HARMONY_TOGGLE,
  COMPARE
}

data class AppDetailToolbarState(
  val baseActionsReady: Boolean = false,
  val onlineRuleAnalysisVisible: Boolean = false,
  val harmonyToggleVisible: Boolean = false,
  val compareVisible: Boolean = false
) {
  val visibleActions: List<AppDetailToolbarAction>
    get() = buildList {
      if (baseActionsReady) {
        if (onlineRuleAnalysisVisible) {
          add(AppDetailToolbarAction.ONLINE_RULE_ANALYSIS)
        }
        if (harmonyToggleVisible) {
          add(AppDetailToolbarAction.HARMONY_TOGGLE)
        }
      }
      if (compareVisible) {
        add(AppDetailToolbarAction.COMPARE)
      }
    }
}
