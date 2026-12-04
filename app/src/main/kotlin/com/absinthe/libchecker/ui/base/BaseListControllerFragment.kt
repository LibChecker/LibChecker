package com.absinthe.libchecker.ui.base

import android.content.res.Configuration
import android.os.Bundle
import android.view.Menu
import android.view.View
import androidx.core.view.MenuProvider
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.viewbinding.ViewBinding
import com.absinthe.libchecker.domain.home.presentation.HomeViewModel
import org.koin.androidx.viewmodel.ext.android.activityViewModel
import rikka.widget.borderview.BorderRecyclerView

abstract class BaseListControllerFragment<T : ViewBinding> :
  BaseFragment<T>(),
  MenuProvider {

  private val homeViewModel: HomeViewModel by activityViewModel()
  internal val searchDelegate = ListSearchDelegate(this) { query ->
    listScreen?.searchCleared = query.isEmpty()
    onListQueryChanged(query)
  }
  internal var listScreen: ListScreenDelegate? = null
    private set
  protected var isListReady = false
  protected var allowRefreshing = false
  protected open val alternateScrollTarget: View? get() = null

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    activity?.addMenuProvider(this, viewLifecycleOwner, Lifecycle.State.RESUMED)
    viewLifecycleOwner.lifecycle.addObserver(object : DefaultLifecycleObserver {
      override fun onPause(owner: LifecycleOwner) {
        searchDelegate.unbind()
      }
    })
  }

  // FragmentStateAdapter caps all non-selected pages at STARTED.
  override fun onResume() {
    super.onResume()
    listScreen?.show(alternateScrollTarget)
  }

  override fun onPause() {
    listScreen?.hide()
    super.onPause()
  }

  internal fun returnToTop() {
    if (allowRefreshing && listScreen?.animateReturnTop() != true) refreshAtTop()
  }

  protected open fun refreshAtTop() = Unit

  protected fun removeMenuProviderPreservingSearch() {
    searchDelegate.unbind()
    activity?.removeMenuProvider(this)
  }

  protected fun restoreListMenu() {
    removeMenuProviderPreservingSearch()
    activity?.addMenuProvider(this, viewLifecycleOwner, Lifecycle.State.RESUMED)
  }

  protected fun bindSearch(menu: Menu, query: String, suppressIme: Boolean = false) {
    searchDelegate.bind(menu, query, homeViewModel.navigation.value.restoreSearch, isListReady, suppressIme)
  }

  protected abstract fun onListQueryChanged(query: String)

  protected fun wireListScreenChrome(list: BorderRecyclerView) {
    listScreen = ListScreenDelegate(this, list)
  }

  protected fun createListScreenLayoutManager(configuration: Configuration) = ListScreenChrome.layoutManager(requireContext(), configuration)

  override fun onConfigurationChanged(newConfig: Configuration) {
    listScreen?.cancelReturnTop()
    super.onConfigurationChanged(newConfig)
  }

  override fun onDestroyView() {
    searchDelegate.unbind()
    listScreen?.dispose()
    listScreen = null
    super.onDestroyView()
  }
}
