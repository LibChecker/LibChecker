package com.absinthe.libchecker.domain.app.detail.ui.dialog

import androidx.fragment.app.FragmentManager
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.domain.app.detail.ui.view.SignatureDetailBottomSheetView
import com.absinthe.libchecker.ui.base.BaseBottomSheetViewDialogFragment
import com.absinthe.libchecker.utils.extensions.copyToClipboard
import com.absinthe.libchecker.utils.extensions.putArguments
import com.absinthe.libchecker.utils.extensions.unsafeLazy
import org.koin.androidx.viewmodel.ext.android.activityViewModel

const val EXTRA_SIGNATURE_DETAIL = "EXTRA_SIGNATURE_DETAIL"

class SignatureDetailBSDFragment : BaseBottomSheetViewDialogFragment<SignatureDetailBottomSheetView>() {

  private val detail by unsafeLazy { arguments?.getString(EXTRA_SIGNATURE_DETAIL).orEmpty() }
  private val viewModel: DetailViewModel by activityViewModel()

  override fun initRootView(): SignatureDetailBottomSheetView = SignatureDetailBottomSheetView(requireContext())

  override fun init() {
    maxPeekHeightPercentage = 0.67f
    root.bind(viewModel.buildSignatureDetailItems(detail)) {
      requireContext().copyToClipboard(detail)
    }
  }

  companion object {
    fun showForPage(manager: FragmentManager, detail: String) {
      val tag = SignatureDetailBSDFragment::class.java.name
      if (manager.isDestroyed || manager.isStateSaved || manager.findFragmentByTag(tag) != null) return
      SignatureDetailBSDFragment().putArguments(
        EXTRA_SIGNATURE_DETAIL to detail
      ).showNow(manager, tag)
    }
  }
}
