package com.absinthe.libchecker.domain.settings.ui

import android.os.Bundle
import com.absinthe.libchecker.R
import com.absinthe.libchecker.databinding.SheetMonitorIntroBinding
import com.absinthe.libchecker.ui.base.BaseBottomSheetViewDialogFragment
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.view.app.BottomSheetScaffoldView
import com.absinthe.libraries.utils.manager.SystemBarManager

class MonitorIntroDialogFragment : BaseBottomSheetViewDialogFragment<BottomSheetScaffoldView>() {
  override fun initRootView() = BottomSheetScaffoldView(requireContext()).apply {
    val padding = 16.dp
    setPadding(padding, padding, padding, (padding - SystemBarManager.navigationBarSize).coerceAtLeast(0))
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
