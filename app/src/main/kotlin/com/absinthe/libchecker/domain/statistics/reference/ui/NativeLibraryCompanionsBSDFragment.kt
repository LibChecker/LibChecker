package com.absinthe.libchecker.domain.statistics.reference.ui

import android.os.Bundle
import android.os.Parcelable
import android.view.View
import androidx.activity.ComponentDialog
import androidx.activity.addCallback
import androidx.core.os.BundleCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.domain.statistics.reference.model.NativeLibraryCompanion
import com.absinthe.libchecker.domain.statistics.reference.presentation.LibReferenceAppsViewModel
import com.absinthe.libchecker.domain.statistics.reference.presentation.NativeLibraryCompanionsViewModel
import com.absinthe.libchecker.domain.statistics.reference.presentation.NativeLibraryCompanionsViewModel.State
import com.absinthe.libchecker.domain.statistics.reference.ui.view.NativeLibraryCompanionsBSDView
import com.absinthe.libchecker.ui.base.BaseBottomSheetViewDialogFragment
import com.absinthe.libchecker.ui.navigation.launchDetailPage
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.extensions.putArguments
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.koin.androidx.viewmodel.ext.android.activityViewModel
import org.koin.androidx.viewmodel.ext.android.viewModel
import timber.log.Timber

class NativeLibraryCompanionsBSDFragment : BaseBottomSheetViewDialogFragment<NativeLibraryCompanionsBSDView>() {
  private val viewModel: NativeLibraryCompanionsViewModel by viewModel()
  private val host: LibReferenceAppsViewModel by activityViewModel()
  private val library get() = requireArguments().getString(LIBRARY_NAME).orEmpty()
  private data class Selection(val name: String, val type: Int)

  private val selected = MutableStateFlow<Selection?>(null)
  private var overviewPosition: Parcelable? = null
  private var detailPosition: Parcelable? = null
  private var failuresVisible = false
  private val collapsed = mutableSetOf<Int>()

  override fun initRootView() = NativeLibraryCompanionsBSDView(requireContext())

  override fun getHeaderContentSpacing(): Int = 0

  override fun init() {
    maxPeekHeightPercentage = 0.8f
    setExternalHeightAnimationRunning(true)
  }

  override fun onStart() {
    super.onStart()
    // Crossing the status bar mid-transition would switch Material's edge-to-edge
    // top padding in a single frame. Keep the fully expanded sheet below that edge.
    val decor = requireActivity().window.decorView
    val insets = ViewCompat.getRootWindowInsets(decor) ?: return
    val top = insets.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()).top
    if (decor.height > top) (requireDialog() as BottomSheetDialog).behavior.maxHeight = decor.height - top
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    selected.value?.let {
      outState.putString("component", it.name)
      outState.putInt("type", it.type)
    }
    if (view != null) savePosition()
    outState.putParcelable("overview", overviewPosition)
    outState.putParcelable("detail", detailPosition)
    outState.putIntArray("collapsed", collapsed.toIntArray())
    outState.putBoolean("failures", failuresVisible)
    outState.putBoolean("singles", viewModel.singlesVisible)
  }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    savedInstanceState?.let { bundle ->
      selected.value = bundle.getString("component")?.let { Selection(it, bundle.getInt("type")) }
      collapsed.addAll(bundle.getIntArray("collapsed")?.toList().orEmpty())
      failuresVisible = bundle.getBoolean("failures")
      viewModel.showSingles(bundle.getBoolean("singles"))
      overviewPosition = BundleCompat.getParcelable(bundle, "overview", Parcelable::class.java)
      detailPosition = BundleCompat.getParcelable(bundle, "detail", Parcelable::class.java)
    }
    val back = (requireDialog() as ComponentDialog).onBackPressedDispatcher.addCallback(viewLifecycleOwner, false) { goBack() }
    viewModel.open(library, host.uiState)
    viewLifecycleOwner.lifecycleScope.launch {
      viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
        combine(viewModel.uiState, selected, ::Pair).collectLatest { (state, selection) ->
          back.isEnabled = selection != null
          when (state) {
            is State.Loading -> root.progress(library, state.progress)

            State.Failed -> root.failed(library, ::retry)

            is State.Ready -> {
              if (!viewModel.isCurrent(state.inputs)) return@collectLatest
              if (selection == null) {
                overview(state)
              } else {
                val item = (state.singles.orEmpty().asSequence() + state.companions.asSequence())
                  .find { it.type == selection.type && it.name == selection.name }
                if (item == null) goBack() else showApps(state, item)
              }
            }
          }
        }
      }
    }
  }

  override fun onStop() {
    savePosition()
    super.onStop()
  }

  private fun savePosition() {
    val position = root.position() ?: return
    if (selected.value == null) overviewPosition = position else detailPosition = position
  }

  private fun goBack() {
    detailPosition = null
    selected.value = null
  }

  private fun retry() {
    goBack()
    failuresVisible = false
    overviewPosition = null
    host.retryNative(library)
  }

  private fun overview(state: State.Ready) {
    root.overview(
      library,
      state,
      overviewPosition,
      failuresVisible,
      toggleFailures = {
        savePosition()
        failuresVisible = !failuresVisible
        overview(state)
      },
      retry = ::retry,
      toggleSingles = {
        savePosition()
        viewModel.showSingles(state.singles == null)
      }
    ) { item ->
      savePosition()
      collapsed.clear()
      val hasVisibleExceptions = item.libraryAppCount > item.withBoth.size || item.componentOnly.size in 1..8
      if (item.withBoth.size > 8 && hasVisibleExceptions) {
        collapsed.add(R.string.lib_reference_companions_both)
      }
      if (item.componentOnly.size > 8) collapsed.add(R.string.lib_reference_companions_component_only)
      selected.value = Selection(item.name, item.type)
    }
  }

  private suspend fun showApps(state: State.Ready, item: NativeLibraryCompanion) {
    val groups = runCatching { viewModel.appGroups(state, item) }.getOrElseRecoverable {
      Timber.w(it)
      root.failed(library, ::retry)
      return
    }
    if (!viewModel.isCurrent(state.inputs)) return
    root.apps(item, groups, collapsed, detailPosition, ::goBack) { app, hasComponent ->
      if (viewModel.isCurrent(state.inputs)) {
        if (hasComponent) activity?.launchDetailPage(app, item.name, item.type) else activity?.launchDetailPage(app, library, NATIVE)
      }
    }
  }

  companion object {
    private const val LIBRARY_NAME = "libraryName"

    fun newInstance(libraryName: String) = NativeLibraryCompanionsBSDFragment().putArguments(LIBRARY_NAME to libraryName)
  }
}
