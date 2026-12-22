package com.absinthe.libchecker.domain.app.detail.model

import org.junit.Assert.assertEquals
import org.junit.Test

class AppDetailToolbarStateTest {

  @Test
  fun defaultStateHasNoVisibleActions() {
    assertEquals(emptyList<AppDetailToolbarAction>(), AppDetailToolbarState().visibleActions)
  }

  @Test
  fun baseStateHidesOnlineRuleAnalysisWithoutSelectedRules() {
    val state = AppDetailToolbarState(baseActionsReady = true)

    assertEquals(
      emptyList<AppDetailToolbarAction>(),
      state.visibleActions
    )
  }

  @Test
  fun baseStateShowsOnlineRuleAnalysisWithSelectedRules() {
    val state = AppDetailToolbarState(
      baseActionsReady = true,
      onlineRuleAnalysisVisible = true
    )

    assertEquals(
      listOf(
        AppDetailToolbarAction.ONLINE_RULE_ANALYSIS
      ),
      state.visibleActions
    )
  }

  @Test
  fun allActionsUseStableDisplayOrder() {
    val state = AppDetailToolbarState(
      baseActionsReady = true,
      onlineRuleAnalysisVisible = true,
      harmonyToggleVisible = true,
      compareVisible = true
    )

    assertEquals(
      listOf(
        AppDetailToolbarAction.ONLINE_RULE_ANALYSIS,
        AppDetailToolbarAction.HARMONY_TOGGLE,
        AppDetailToolbarAction.COMPARE
      ),
      state.visibleActions
    )
  }

  @Test
  fun compareCanAppearBeforeBaseSetup() {
    val state = AppDetailToolbarState(compareVisible = true, onlineRuleAnalysisVisible = true)
    assertEquals(listOf(AppDetailToolbarAction.COMPARE), state.visibleActions)
  }
}
