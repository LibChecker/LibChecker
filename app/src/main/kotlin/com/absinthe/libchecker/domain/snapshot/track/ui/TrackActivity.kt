package com.absinthe.libchecker.domain.snapshot.track.ui

import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.appcompat.widget.SearchView
import androidx.core.view.MenuProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.SimpleItemAnimator
import com.absinthe.libchecker.R
import com.absinthe.libchecker.databinding.ActivityTrackBinding
import com.absinthe.libchecker.domain.app.list.GetRandomAppIconUseCase
import com.absinthe.libchecker.domain.snapshot.track.presentation.TrackListUiState
import com.absinthe.libchecker.domain.snapshot.track.presentation.TrackViewModel
import com.absinthe.libchecker.domain.snapshot.track.ui.adapter.TrackAdapter
import com.absinthe.libchecker.domain.snapshot.track.ui.view.TrackItemView
import com.absinthe.libchecker.ui.base.BaseActivity
import com.absinthe.libchecker.utils.extensions.applySystemBarsPadding
import com.absinthe.libchecker.view.app.BlurCoordinatorLayout
import com.absinthe.libchecker.view.app.DotLoadingView
import com.absinthe.libchecker.view.app.EmptyListView
import com.absinthe.libchecker.view.app.installAppbarBlur
import kotlinx.coroutines.launch
import me.zhanghai.android.fastscroll.FastScrollerBuilder
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel
import rikka.widget.borderview.BorderView

class TrackActivity :
  BaseActivity<ActivityTrackBinding>(),
  SearchView.OnQueryTextListener,
  MenuProvider {

  override fun inflateBinding(inflater: LayoutInflater) = ActivityTrackBinding.inflate(inflater)

  private val viewModel: TrackViewModel by viewModel()
  private val getRandomAppIcon: GetRandomAppIconUseCase by inject()
  private val adapter = TrackAdapter { packageName, checked -> viewModel.setPackageTracked(packageName, checked) }
  private var menu: Menu? = null
  private var isEmptyStateViewReady = false
  private var blurContainer: BlurCoordinatorLayout? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    initView()
    observeTrackList()
    viewModel.loadTrackList()
  }

  private fun initView() {
    addMenuProvider(this, this, Lifecycle.State.CREATED)
    setSupportActionBar(binding.toolbar)
    blurContainer = binding.container.installAppbarBlur(android.R.id.list, appearanceSettings.isBlurDesign)
    binding.appbar.setLiftOnScrollTargetView(binding.list)
    (binding.appbar.parent as ViewGroup).bringChildToFront(binding.appbar)
    supportActionBar?.setDisplayHomeAsUpEnabled(true)
    binding.toolbar.title = getString(R.string.album_item_track_title)

    binding.list.apply {
      (itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
      adapter = this@TrackActivity.adapter
      applySystemBarsPadding(top = true, bottom = true)
      layoutManager = LinearLayoutManager(this@TrackActivity)
      borderVisibilityChangedListener =
        BorderView.OnBorderVisibilityChangedListener { top: Boolean, _: Boolean, _: Boolean, _: Boolean ->
          blurContainer?.setAppbarContentUnderlap(!top)
          if (blurContainer?.blurEnabled != true) {
            binding.appbar.isLifted = !top
          }
        }
      FastScrollerBuilder(this).useMd2Style().build()
    }
    adapter.apply {
      setOnItemClickListener { _, view, _ ->
        (view as TrackItemView).container.switch.toggle()
      }
      stateView = DotLoadingView(this@TrackActivity).apply {
        loadingView.setAppIconHighlightProvider { getRandomAppIcon() }
      }
      isStateViewEnable = true
    }
  }

  override fun onBlurDesignChanged(enabled: Boolean) {
    blurContainer?.setBlurEnabled(enabled)
  }

  private fun observeTrackList() {
    lifecycleScope.launch {
      lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
        viewModel.uiState.collect(::renderTrackList)
      }
    }
  }

  internal val loadFailed get() = viewModel.uiState.value.loadFailed
  internal val displayedTrackCount get() = adapter.data.size.takeIf { isEmptyStateViewReady && !viewModel.uiState.value.isLoading }

  private fun renderTrackList(state: TrackListUiState) {
    if (state.loadFailed) {
      adapter.stateView = EmptyListView(this).apply {
        text.setText(R.string.package_list_load_failed)
        isFocusable = true
        setOnClickListener { viewModel.loadTrackList() }
      }
      return
    }
    menu?.findItem(R.id.search)?.isVisible = state.isSearchVisible
    // Prevent BRVAH from inserting the new rows before removing its state view.
    val shouldRestoreStateView =
      adapter.data.isEmpty() && state.items.isNotEmpty() && adapter.isStateViewEnable
    if (shouldRestoreStateView) {
      adapter.isStateViewEnable = false
    }
    adapter.setDiffNewData(state.items.toMutableList()) {
      if (!state.isLoading && !isEmptyStateViewReady) {
        adapter.stateView =
          EmptyListView(this@TrackActivity).apply {
            layoutParams = FrameLayout.LayoutParams(
              FrameLayout.LayoutParams.MATCH_PARENT,
              FrameLayout.LayoutParams.MATCH_PARENT
            ).also {
              it.gravity = Gravity.CENTER
            }
          }
        isEmptyStateViewReady = true
      }
      if (shouldRestoreStateView) {
        adapter.isStateViewEnable = true
      }
    }
  }

  override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
    menuInflater.inflate(R.menu.common_search_menu, menu)
    this.menu = menu

    val searchView = SearchView(this).apply {
      setIconifiedByDefault(false)
      setOnQueryTextListener(this@TrackActivity)
      queryHint = getText(R.string.search_hint)
      isQueryRefinementEnabled = true

      findViewById<View>(androidx.appcompat.R.id.search_plate).apply {
        setBackgroundColor(Color.TRANSPARENT)
      }
    }

    menu.findItem(R.id.search)?.apply {
      setShowAsAction(MenuItem.SHOW_AS_ACTION_COLLAPSE_ACTION_VIEW or MenuItem.SHOW_AS_ACTION_IF_ROOM)
      actionView = searchView

      if (!viewModel.uiState.value.isSearchVisible) {
        isVisible = false
      }
    }
  }

  override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
    if (menuItem.itemId == android.R.id.home) {
      onBackPressedDispatcher.onBackPressed()
    }
    return true
  }

  override fun onQueryTextSubmit(query: String?): Boolean {
    return false
  }

  override fun onQueryTextChange(newText: String): Boolean {
    viewModel.setQuery(newText)
    return false
  }
}
