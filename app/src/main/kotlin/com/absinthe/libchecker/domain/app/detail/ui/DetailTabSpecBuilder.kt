package com.absinthe.libchecker.domain.app.detail.ui

import android.content.Context
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.METADATA
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.PERMISSION
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.annotation.SIGNATURES
import com.absinthe.libchecker.annotation.STATIC
import com.absinthe.libchecker.constant.AbilityType
import com.absinthe.libchecker.domain.app.detail.navigation.STATIC_LIBRARY_POSITION

data class DetailTabItem(
  val type: Int,
  val title: CharSequence,
  val ability: Boolean = false
)

data class DetailTabSpec(
  val items: List<DetailTabItem> = emptyList()
) {
  val types: List<Int>
    get() = items.map(DetailTabItem::type)

  fun itemAt(position: Int): DetailTabItem? {
    return items.getOrNull(position)
  }

  fun withStaticLibraryTab(title: CharSequence): DetailTabSpec {
    if (items.any { it.type == STATIC }) {
      return this
    }
    val insertionIndex = STATIC_LIBRARY_POSITION.coerceAtMost(items.size)
    return copy(
      items = items.toMutableList().apply {
        add(insertionIndex, DetailTabItem(STATIC, title))
      }
    )
  }
}

class DetailTabSpecBuilder(private val context: Context) {

  fun build(isHarmonyMode: Boolean, isApkPreview: Boolean): DetailTabSpec {
    val items = buildList {
      add(DetailTabItem(NATIVE, context.getText(R.string.ref_category_native)))
      val titles = if (isHarmonyMode) abilityTitles else androidTitles
      titles.forEach { (type, title) ->
        add(DetailTabItem(type, context.getText(title), ability = isHarmonyMode))
      }
      if (!isApkPreview) add(DetailTabItem(SIGNATURES, context.getText(R.string.ref_category_signatures)))
    }
    return DetailTabSpec(items)
  }

  private companion object {
    val androidTitles = mapOf(
      SERVICE to R.string.ref_category_service,
      ACTIVITY to R.string.ref_category_activity,
      RECEIVER to R.string.ref_category_br,
      PROVIDER to R.string.ref_category_cp,
      PERMISSION to R.string.ref_category_perm,
      METADATA to R.string.ref_category_metadata
    )

    val abilityTitles = mapOf(
      AbilityType.PAGE to R.string.ability_page,
      AbilityType.SERVICE to R.string.ability_service,
      AbilityType.WEB to R.string.ability_web,
      AbilityType.DATA to R.string.ability_data
    )
  }
}
