package com.absinthe.libchecker.ui.base

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.LifecycleOwner
import androidx.viewbinding.ViewBinding
import com.absinthe.libchecker.utils.extensions.applySystemBarsPadding

interface ListInsetsHost {
  fun registerHomeListInsets(view: View, owner: LifecycleOwner)
}

abstract class BaseFragment<VB : ViewBinding> :
  Fragment(),
  IBinding<VB> {

  private var _binding: VB? = null

  /**
   * You can't call [binding] after [onDestroyView]
   */
  override val binding: VB get() = checkNotNull(_binding) { "Binding has been destroyed" }

  override fun onCreateView(
    inflater: LayoutInflater,
    container: ViewGroup?,
    savedInstanceState: Bundle?
  ): View {
    _binding = inflateBinding(layoutInflater)
    return binding.root
  }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    init()
    view.findViewById<View>(android.R.id.list)?.let { list ->
      (activity as? IAppBarContainer)?.prepareAppbarContentInset(list)
      val home = activity as? ListInsetsHost
      if (home != null) home.registerHomeListInsets(list, viewLifecycleOwner) else list.applySystemBarsPadding(bottom = true)
    }
  }

  abstract fun init()

  fun isBindingInitialized(): Boolean {
    return _binding != null
  }

  override fun onDestroyView() {
    _binding = null
    super.onDestroyView()
  }
}
