package com.absinthe.libchecker.domain.statistics.reference.ui.view

import android.content.Context
import android.util.TypedValue
import android.view.ViewGroup
import androidx.annotation.StringRes
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.ConcatAdapter
import com.absinthe.libchecker.R
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.list.model.AppListRenderState
import com.absinthe.libchecker.domain.statistics.reference.presentation.NativeLibraryCompanionsViewModel.AppGroups
import com.absinthe.libchecker.ui.adapter.AppAdapter
import com.absinthe.libchecker.ui.adapter.BindOnlyAdapter
import com.absinthe.libchecker.ui.app.BottomSheetRecyclerView
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.view.app.BottomSheetScaffoldView

class NativeLibraryCompanionAppsBSDView(
  context: Context,
  private val onAppClick: (item: LCItem, hasComponent: Boolean) -> Unit
) : BottomSheetScaffoldView(context) {

  private val list = BottomSheetRecyclerView(context).apply {
    configureVerticalList()
    itemAnimator = null
    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    setPadding(0, 0, 0, 16.dp)
  }

  init {
    setPadding(0, 16.dp, 0, 0)
    addView(list)
  }

  fun setComponentName(name: String) {
    header.title.text = name
  }

  internal fun bind(groups: AppGroups) {
    list.adapter = ConcatAdapter().apply {
      addGroup(R.string.lib_reference_companions_both, groups.withBoth, groups.rows, hasComponent = true)
      addGroup(R.string.lib_reference_companions_library_only, groups.libraryOnly, groups.rows, hasComponent = false)
      addGroup(R.string.lib_reference_companions_component_only, groups.componentOnly, groups.rows, hasComponent = true)
    }
  }

  private fun ConcatAdapter.addGroup(
    @StringRes title: Int,
    items: List<LCItem>,
    rows: AppListRenderState,
    hasComponent: Boolean
  ) {
    val titleAdapter = BindOnlyAdapter(::GroupTitleView) { text: String -> this.text = text }
    titleAdapter.setList(listOf(context.getString(title, items.size)))
    addAdapter(titleAdapter)
    if (items.isEmpty()) return
    val appAdapter = AppAdapter(AppAdapter.CardMode.TRANSPARENT)
    appAdapter.bind(rows)
    appAdapter.setList(items)
    appAdapter.setOnItemClickListener { _, _, position -> onAppClick(appAdapter.getItem(position), hasComponent) }
    addAdapter(appAdapter)
  }

  private class GroupTitleView(context: Context) : AppCompatTextView(context) {
    init {
      layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
      setPaddingRelative(24.dp, 12.dp, 24.dp, 4.dp)
      setTextColor(context.getColorByAttr(androidx.appcompat.R.attr.colorPrimary))
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
      ViewCompat.setAccessibilityHeading(this, true)
    }
  }
}
