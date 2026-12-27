package com.absinthe.libchecker.domain.app.detail.ui.dialog

import android.view.ViewGroup
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_TEXT
import com.absinthe.libchecker.domain.app.detail.ui.view.XmlBottomSheetView
import com.absinthe.libchecker.ui.base.BaseBottomSheetViewDialogFragment
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.fullWidthParams

class XmlBSDFragment : BaseBottomSheetViewDialogFragment<XmlBottomSheetView>() {

  private val text by lazy { arguments?.getCharSequence(EXTRA_TEXT) }

  override fun initRootView(): XmlBottomSheetView = XmlBottomSheetView(requireContext())

  override fun init() {
    maxPeekHeightPercentage = 0.67f
    root.apply {
      layoutParams = fullWidthParams(ViewGroup::LayoutParams)
      setPadding(24.dp, 16.dp, 24.dp, 0)
      setText(text)
    }
  }
}
