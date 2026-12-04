package com.absinthe.libchecker.domain.settings.ui

import android.os.Bundle
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.FragmentTransaction
import androidx.fragment.app.commit
import androidx.fragment.app.commitNow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.absinthe.libchecker.R
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.about.ui.AboutFragment
import com.absinthe.libchecker.domain.home.presentation.HomeDestination
import com.absinthe.libchecker.domain.home.presentation.HomeViewModel
import com.absinthe.libchecker.domain.home.presentation.SettingsSubpage
import kotlinx.coroutines.launch
import org.koin.androidx.viewmodel.ext.android.activityViewModel

internal const val APPEARANCE_PREFERENCE_KEY = "appearance"

class SettingsContainerFragment : Fragment(R.layout.fragment_settings_container) {
  private val home: HomeViewModel by activityViewModel()
  private val backStackListener = FragmentManager.OnBackStackChangedListener { updateNavigation() }

  private val currentPage get() = childFragmentManager.findFragmentById(R.id.settings_content)

  private val subpage
    get() = when (currentPage) {
      is AppearanceSettingsFragment -> SettingsSubpage.APPEARANCE
      is AboutFragment -> SettingsSubpage.ABOUT
      else -> null
    }

  private val backCallback = object : OnBackPressedCallback(false) {
    override fun handleOnBackPressed() {
      closeSubpage()
    }
  }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, backCallback)
    childFragmentManager.addOnBackStackChangedListener(backStackListener)
    viewLifecycleOwner.lifecycleScope.launch {
      viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
        home.navigation.collect { state ->
          if (state.destination != HomeDestination.SETTINGS) closeSubpage()
        }
      }
    }
    if (savedInstanceState == null) {
      childFragmentManager.commitNow {
        replace(R.id.settings_content, SettingsFragment::class.java, null)
      }
    }
  }

  fun openAppearance() {
    openSubpage(AppearanceSettingsFragment::class.java, APPEARANCE_PREFERENCE_KEY)
  }

  fun openAbout() {
    openSubpage(AboutFragment::class.java, Constants.PREF_ABOUT)
  }

  private fun openSubpage(destination: Class<out Fragment>, key: String) {
    if (childFragmentManager.isStateSaved || subpage != null) return
    childFragmentManager.commit {
      setReorderingAllowed(true)
      setTransition(FragmentTransaction.TRANSIT_FRAGMENT_MATCH_ACTIVITY_OPEN)
      replace(R.id.settings_content, destination, null)
      addToBackStack(key)
    }
  }

  private fun closeSubpage() {
    if (!childFragmentManager.isStateSaved && childFragmentManager.backStackEntryCount > 0) {
      childFragmentManager.popBackStackImmediate()
    }
  }

  override fun onResume() {
    super.onResume()
    updateNavigation()
  }

  override fun onPause() {
    backCallback.isEnabled = false
    super.onPause()
  }

  override fun onDestroyView() {
    childFragmentManager.removeOnBackStackChangedListener(backStackListener)
    super.onDestroyView()
  }

  private fun updateNavigation() {
    backCallback.isEnabled = isResumed && subpage != null
    home.showSettingsSubpage(subpage)
  }
}
