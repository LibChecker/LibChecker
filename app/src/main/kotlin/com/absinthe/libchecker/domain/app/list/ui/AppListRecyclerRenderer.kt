package com.absinthe.libchecker.domain.app.list.ui

import androidx.core.view.children
import androidx.core.view.doOnPreDraw
import androidx.recyclerview.widget.RecyclerView
import com.absinthe.libchecker.domain.app.list.GetAppLightColorUseCase
import com.absinthe.libchecker.domain.app.list.TRACE_APP_LIST_APPLY_UPDATE_MAIN
import com.absinthe.libchecker.domain.app.list.presentation.AppListLight
import com.absinthe.libchecker.domain.app.list.presentation.AppListUiState
import com.absinthe.libchecker.domain.app.list.presentation.appListLight
import com.absinthe.libchecker.domain.app.list.traceAppListSection
import com.absinthe.libchecker.domain.app.list.ui.adapter.AppAdapter
import com.absinthe.libchecker.domain.app.list.usecase.BuildAppListUpdatePlanUseCase
import com.absinthe.libchecker.ui.animator.ParticleRemoveItemAnimator
import com.absinthe.libchecker.ui.animator.positionAtTop
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.setSpaceFooterView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class AppListRecyclerRenderer(
  private val list: RecyclerView,
  private val adapter: AppAdapter,
  private val scope: CoroutineScope,
  private val buildPlan: BuildAppListUpdatePlanUseCase,
  private val getLightColor: GetAppLightColorUseCase,
  private val canShowLight: () -> Boolean,
  private val visibleBottom: () -> Int,
  private val showLight: (Int, Boolean) -> Unit,
  private val clearLight: () -> Unit,
  private val cancelReturnTop: () -> Unit,
  private val onCommitted: (AppListUiState.Content) -> Unit,
  private val onRowsDisplayed: (AppListUiState.Content) -> Unit
) {
  private val animator = ParticleRemoveItemAnimator().apply { supportsChangeAnimations = false }
  private var submitted: AppListUiState.Content? = null
  private var visibilityVersion = 0L
  private var applied: AppListUiState.Content? = null
  private var renderJob: Job? = null
  private var lightJob: Job? = null
  private var highlightPending = false
  private var returnTopPending = false
  private var userScrolled = false

  private val scrollListener = object : RecyclerView.OnScrollListener() {
    override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
      if (newState == RecyclerView.SCROLL_STATE_DRAGGING) onUserScrolled()
    }
  }

  init {
    list.adapter = adapter
    list.itemAnimator = animator
    list.addOnScrollListener(scrollListener)
  }

  fun onUserScrolled() {
    userScrolled = true
  }

  fun updateHighlight(query: String) {
    highlightPending = true
    adapter.bind(adapter.renderState.copy(highlightText = query))
  }

  fun invalidate(returnTop: Boolean = false) {
    returnTopPending = returnTopPending || returnTop
    submitted = null
    renderJob?.cancel()
  }

  fun dispose() {
    invalidate()
    hideLight()
    list.removeOnScrollListener(scrollListener)
    list.itemAnimator = null
    list.adapter = null
  }

  fun render(next: AppListUiState.Content) {
    renderJob?.cancel()
    submitted = next
    renderJob = scope.launch {
      val previous = applied
      if (previous != null && previous.generation == next.generation) {
        val changed = withContext(Dispatchers.Default) {
          previous.rows.changedRows(next.items, previous.preparedCount until next.preparedCount, next.rows.itemViewStates)
        }
        adapter.bind(next.rows)
        changed.forEach { adapter.notifyItemChanged(it) }
        applied = next
        return@launch
      }

      // A superseded diff can still commit while the next plan is being computed.
      val current = adapter.items
      val displayedRows = adapter.renderState
      val plan = withContext(Dispatchers.Default) {
        buildPlan(current, displayedRows, next)
      }
      if (adapter.items !== current) {
        render(next)
        return@launch
      }
      traceAppListSection(TRACE_APP_LIST_APPLY_UPDATE_MAIN) {
        val visibility = visibilityVersion
        val light = pendingLight(next, plan.removedPositions)
        animator.prepareParticleRemovals(plan.particleRemovalItemIds)
        adapter.submitList(next.items) {
          if (submitted !== next) return@submitList
          val syncChanged = previous?.let { it.revision != next.revision } == true
          val returning = returnTopPending || (syncChanged && !highlightPending && !userScrolled && current.isNotEmpty())
          returnTopPending = false
          adapter.bind(next.rows)
          plan.changedRows.forEach { adapter.notifyItemChanged(it) }
          if (highlightPending || displayedRows.highlightText != next.rows.highlightText) adapter.notifyHighlightTextChanged()
          highlightPending = false
          applied = next
          onCommitted(next)
          // RecyclerView can consume offscreen changes without another layout pass.
          if (list.hasPendingAdapterUpdates()) {
            list.doOnPreDraw { if (submitted === next) onRowsDisplayed(next) }
            list.invalidate()
          } else {
            onRowsDisplayed(next)
          }
          adapter.setSpaceFooterView()
          if (returning) {
            cancelReturnTop()
            list.post { if (list.adapter === adapter && applied?.generation == next.generation) list.positionAtTop() }
          }
          if (visibility == visibilityVersion && light != null && light.shouldPlay(returning)) playLight(light)
        }
      }
    }
  }

  private fun pendingLight(next: AppListUiState.Content, removed: List<Int>): AppListLight? {
    val previous = applied ?: return null
    if (!canShowLight() || !list.isShown) return null
    val added = next.items.firstOrNull()?.packageName?.takeUnless { it in previous.backingPackageNames }
    if (added == null && removed.isEmpty()) return null
    // Measure the old layout, excluding rows obscured by the app bar or keyboard.
    val bottom = visibleBottom()
    val visible = list.children
      .filter { it.bottom > list.paddingTop && it.top < bottom }
      .map { list.getChildAdapterPosition(it) }
      .filter { it in adapter.data.indices }
      .toList()
    if (visible.isEmpty()) return null
    return appListLight(added, list.canScrollVertically(-1), removed, visible.min()..visible.max())
  }

  private fun playLight(light: AppListLight) {
    if (!canShowLight()) return
    lightJob?.cancel()
    lightJob = scope.launch {
      val color = when (light) {
        is AppListLight.Install -> {
          val accent = getLightColor(light.packageName)
          if (!list.canScrollVertically(-1) || adapter.data.firstOrNull()?.packageName != light.packageName) return@launch
          accent ?: list.context.getColorByAttr(androidx.appcompat.R.attr.colorPrimary)
        }

        is AppListLight.Removal -> 0xFFFF555E.toInt()
      }
      if (canShowLight()) showLight(color, light == AppListLight.Removal.BOTTOM)
    }
  }

  fun hideLight() {
    visibilityVersion++
    lightJob?.cancel()
    clearLight()
  }
}
