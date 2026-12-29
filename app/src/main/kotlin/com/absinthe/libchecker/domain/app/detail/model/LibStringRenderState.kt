package com.absinthe.libchecker.domain.app.detail.model

import com.absinthe.libchecker.constant.options.AdvancedOptions
import com.absinthe.libchecker.domain.rules.RuleInfo

data class LibStringRenderState(
  val itemDisplayOptions: Int = AdvancedOptions.ITEM_DEFAULT_OPTIONS,
  val colorfulRuleIcon: Boolean = true,
  val highlightText: String = "",
  val processMode: Boolean = false,
  val processColors: Map<String, Int> = emptyMap(),
  val highlightPosition: Int = NO_HIGHLIGHT_POSITION
) {

  companion object {
    const val NO_HIGHLIGHT_POSITION = -1
  }
}

sealed interface LibStringAction {
  data class SdkClicked(val rule: RuleInfo) : LibStringAction

  data class MetadataResourceClicked(
    val item: LibStringItemChip,
    val display: LibStringMetadataItemDisplay
  ) : LibStringAction
}
