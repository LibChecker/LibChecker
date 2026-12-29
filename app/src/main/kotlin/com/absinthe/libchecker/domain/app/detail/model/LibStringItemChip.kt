package com.absinthe.libchecker.domain.app.detail.model

import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.domain.rules.RuleInfo

data class LibStringItemChip(
  val item: LibStringItem,
  val rule: RuleInfo?,
  val labels: List<String> = emptyList(),
  val nativeDisplayData: NativeLibraryItemDisplayData? = null,
  val suggestion: SdkSuggestion? = null,
  val group: SdkGroup? = null
)

data class NativeLibraryItemDisplayData(
  val sizeText: String,
  val labels: List<String>
)

internal fun List<LibStringItemChip>.sortedForDetail(type: Int, recognizedFirst: Boolean): List<LibStringItemChip> = when {
  recognizedFirst -> sortedWith(compareByDescending<LibStringItemChip> { it.rule != null }.thenBy { it.item.name })
  type == NATIVE -> sortedByDescending { it.item.size }
  else -> sortedByDescending { it.item.name }
}
