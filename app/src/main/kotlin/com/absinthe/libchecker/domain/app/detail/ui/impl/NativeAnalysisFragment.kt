package com.absinthe.libchecker.domain.app.detail.ui.impl

import android.view.LayoutInflater
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.databinding.FragmentLibNativeBinding
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_PACKAGE_NAME
import com.absinthe.libchecker.domain.app.detail.ui.base.BaseDetailFragment
import com.absinthe.libchecker.domain.app.detail.ui.base.EXTRA_TYPE
import com.absinthe.libchecker.utils.extensions.putArguments
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.launch

class NativeAnalysisFragment : BaseDetailFragment<FragmentLibNativeBinding>() {

  override fun inflateBinding(inflater: LayoutInflater) = FragmentLibNativeBinding.inflate(inflater)

  override fun getRecyclerView() = binding.list
  override fun init() {
    super.init()
    binding.apply {
      tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
        override fun onTabSelected(tab: TabLayout.Tab) {
          if (session == viewModel.tabs.session) viewModel.tabs.selectAbi(tab.text.toString())
        }

        override fun onTabUnselected(tab: TabLayout.Tab?) {}
        override fun onTabReselected(tab: TabLayout.Tab?) {}
      })
    }

    viewLifecycleOwner.lifecycleScope.launch {
      viewModel.tabs.state.collect { state ->
        if (state.session != session) return@collect
        val layout = binding.tabLayout
        if ((0 until layout.tabCount).map { layout.getTabAt(it)?.text } != state.abis) {
          layout.removeAllTabs()
          state.abis.forEach { layout.addTab(layout.newTab().setText(it), false) }
        }
        layout.isVisible = state.abis.size > 1
        val index = state.abis.indexOf(state.selectedAbi)
        if (index >= 0 && index != layout.selectedTabPosition) layout.getTabAt(index)?.select()
      }
    }
  }

  companion object {
    fun newInstance(packageName: String): NativeAnalysisFragment {
      return NativeAnalysisFragment().putArguments(
        EXTRA_PACKAGE_NAME to packageName,
        EXTRA_TYPE to NATIVE
      )
    }
  }
}
