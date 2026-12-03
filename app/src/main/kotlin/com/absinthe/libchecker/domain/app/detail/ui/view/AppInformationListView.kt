package com.absinthe.libchecker.domain.app.detail.ui.view

import android.content.Context
import com.absinthe.libchecker.ui.app.BottomSheetRecyclerView
import com.absinthe.libchecker.utils.extensions.applySystemBarsPadding
import com.absinthe.libchecker.utils.extensions.dp
import rikka.widget.borderview.BorderView

internal abstract class AppInformationListView(context: Context) : BottomSheetRecyclerView(context) {
  init {
    configureVerticalList()
    setPadding(16.dp, 0, 16.dp, 12.dp)
    applySystemBarsPadding(bottom = true)
    setBorderTopVisibility(BorderView.BorderVisibility.NEVER)
    setBorderBottomVisibility(BorderView.BorderVisibility.NEVER)
    itemAnimator = null
  }
}
