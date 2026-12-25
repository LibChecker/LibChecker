package com.absinthe.libchecker.domain.app.detail.ui.impl

import android.view.LayoutInflater
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.databinding.FragmentLibComponentBinding
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_PACKAGE_NAME
import com.absinthe.libchecker.domain.app.detail.ui.base.BaseDetailFragment
import com.absinthe.libchecker.domain.app.detail.ui.base.EXTRA_TYPE
import com.absinthe.libchecker.utils.extensions.putArguments

class DetailListFragment : BaseDetailFragment<FragmentLibComponentBinding>() {
  override fun inflateBinding(inflater: LayoutInflater) = FragmentLibComponentBinding.inflate(inflater)
  override fun getRecyclerView() = binding.list

  companion object {

    fun newInstance(packageName: String, @LibType type: Int) = DetailListFragment().putArguments(
      EXTRA_PACKAGE_NAME to packageName,
      EXTRA_TYPE to type
    )
  }
}
