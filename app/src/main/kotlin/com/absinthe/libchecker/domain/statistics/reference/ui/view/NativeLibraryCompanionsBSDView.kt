package com.absinthe.libchecker.domain.statistics.reference.ui.view

import android.content.Context
import android.util.TypedValue
import android.view.Gravity
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.view.isVisible
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.statistics.reference.model.NativeLibraryCompanion
import com.absinthe.libchecker.domain.statistics.reference.presentation.NativeLibraryCompanionsViewModel.State
import com.absinthe.libchecker.ui.adapter.BindOnlyAdapter
import com.absinthe.libchecker.ui.app.BottomSheetRecyclerView
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.view.app.BottomSheetScaffoldView
import com.absinthe.libchecker.view.app.DotLoadingView

class NativeLibraryCompanionsBSDView(
  context: Context,
  private val onCompanionClick: (NativeLibraryCompanion) -> Unit
) : BottomSheetScaffoldView(context) {

  private val adapter = BindOnlyAdapter(::NativeLibraryCompanionItemView) { item: NativeLibraryCompanion ->
    bind(item)
    setOnClickListener { onCompanionClick(item) }
  }

  private val message = AppCompatTextView(context).apply {
    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).also {
      it.marginStart = 24.dp
      it.marginEnd = 24.dp
      it.bottomMargin = 8.dp
    }
    gravity = Gravity.CENTER
    setTextColor(context.getColorByAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
  }

  private val loading = DotLoadingView(context).apply {
    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 200.dp)
  }

  private val list = BottomSheetRecyclerView(context).apply {
    configureVerticalList()
    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    adapter = this@NativeLibraryCompanionsBSDView.adapter
    setPadding(0, 0, 0, 16.dp)
  }

  init {
    setPadding(0, 16.dp, 0, 0)
    header.title.text = context.getString(R.string.lib_reference_companions)
    addView(message)
    addView(loading)
    addView(list)
  }

  internal fun bind(state: State) {
    loading.isVisible = state is State.Loading
    list.isVisible = state is State.Ready
    message.isVisible = state !is State.Loading
    when (state) {
      is State.Loading -> loading.setProgress(state.progress)

      State.Failed -> message.setText(R.string.package_list_load_failed)

      is State.Ready -> {
        val result = state.result
        message.text = if (result.companions.isEmpty()) {
          context.getString(R.string.lib_reference_companions_empty)
        } else {
          context.getString(R.string.lib_reference_companions_summary, result.libraryAppCount, result.otherAppCount)
        }
        adapter.setList(result.companions)
      }
    }
  }
}
