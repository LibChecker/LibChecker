package com.absinthe.libchecker.domain.settings.ui

import android.os.Bundle
import com.absinthe.libchecker.R
import com.absinthe.libchecker.databinding.SheetMonitorIntroBinding
import com.absinthe.libchecker.ui.base.BaseBottomSheetViewDialogFragment
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.view.app.BottomSheetScaffoldView
import com.absinthe.libchecker.view.app.applySheetPadding

class MonitorIntroDialogFragment : BaseBottomSheetViewDialogFragment<BottomSheetScaffoldView>() {
  override fun initRootView() = BottomSheetScaffoldView(requireContext()).apply {
    applySheetPadding(16.dp)
    getHeaderView().title.setText(R.string.component_monitor)
  }

  override fun init() {
    val binding = SheetMonitorIntroBinding.inflate(layoutInflater, root, true)
    binding.continueButton.setOnClickListener {
      it.isEnabled = false
      parentFragmentManager.setFragmentResult(MonitorIntroDialogFragment::class.java.name, Bundle.EMPTY)
      dismiss()
    }
  }
}
