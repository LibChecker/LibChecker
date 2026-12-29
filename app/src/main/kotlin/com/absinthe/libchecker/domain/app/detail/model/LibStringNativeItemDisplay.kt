package com.absinthe.libchecker.domain.app.detail.model

import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.constant.options.AdvancedOptions
import com.absinthe.libchecker.domain.rules.RuleInfo

data class LibStringNativeItemDisplay(
  override val name: LibStringItemNameDisplay,
  val sizeText: String,
  val labels: List<String>,
  val rule: RuleInfo?,
  override val contentDescription: String
) : LibStringItemDisplay {

  companion object {
    fun create(
      item: LibStringItemChip,
      itemDisplayOptions: Int
    ): LibStringNativeItemDisplay {
      val displayData = checkNotNull(item.nativeDisplayData) {
        "NativeLibraryItemDisplayData is required for native library rows."
      }
      val name = LibStringItemNameDisplay.create(
        item = item.item,
        type = NATIVE,
        itemDisplayOptions = itemDisplayOptions
      )
      val rule = item.rule.takeIf {
        itemDisplayOptions.isOptionEnabled(AdvancedOptions.SHOW_MARKED_LIB)
      }
      val labels = displayData.labels.toList()
      val secondaryText = buildString {
        append(displayData.sizeText)
        labels.forEach { label ->
          append(' ').append(label).append(' ')
        }
      }

      return LibStringNativeItemDisplay(
        name = name,
        sizeText = displayData.sizeText,
        labels = labels,
        rule = rule,
        contentDescription = buildDetailItemDescription(
          name.text,
          secondaryText,
          rule?.label
        )
      )
    }
  }
}
