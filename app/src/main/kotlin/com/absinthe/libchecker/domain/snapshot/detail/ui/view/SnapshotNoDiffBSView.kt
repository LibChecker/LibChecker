package com.absinthe.libchecker.domain.snapshot.detail.ui.view

import android.content.Context
import android.view.View
import android.view.View.OnClickListener
import android.view.ViewGroup
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.snapshot.detail.ui.model.SnapshotNoDiffMode
import com.absinthe.libchecker.domain.snapshot.detail.ui.model.SnapshotNoDiffRenderState
import com.absinthe.libchecker.domain.snapshot.detail.ui.model.SnapshotNoDiffTitleIconRenderState
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.fullWidthParams
import com.absinthe.libchecker.view.app.BottomSheetScaffoldView

class SnapshotNoDiffBSView(context: Context) : BottomSheetScaffoldView(context) {

  private val title = SnapshotTitleView(context).apply {
    layoutParams = fullWidthParams(::LayoutParams)
  }

  private var stubView: View? = null

  init {
    layoutParams =
      LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    setPadding(24.dp, 16.dp, 24.dp, 0)
    header.title.text = context.getString(R.string.detail)
    addView(title)
  }

  fun render(state: SnapshotNoDiffRenderState) {
    title.render(state.title, copyPrimaryText = false)
    setMode(state)
  }

  fun renderTitleIcon(
    state: SnapshotNoDiffTitleIconRenderState,
    onClickListener: OnClickListener? = null
  ) {
    title.setIconSource(state.iconSource)
    title.setIconClickListener(onClickListener.takeIf { state.opensDetailOnClick })
  }

  private fun setMode(state: SnapshotNoDiffRenderState) {
    stubView?.let {
      if (it.parent != null) {
        (it.parent as ViewGroup).removeView(it)
      }
    }
    stubView = when (state.mode) {
      SnapshotNoDiffMode.New -> SnapshotPackageChangeView(
        context,
        R.drawable.ic_yes,
        R.string.snapshot_detail_new_install_title,
        state.incompleteMessage
      )

      SnapshotNoDiffMode.Deleted -> SnapshotPackageChangeView(
        context,
        R.drawable.ic_no,
        R.string.snapshot_detail_deleted_title,
        state.incompleteMessage
      )

      SnapshotNoDiffMode.NothingChanged -> SnapshotEmptyView(context)
    }.apply {
      layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    }.also(::addView)
  }
}
