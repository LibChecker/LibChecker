package com.absinthe.libchecker.domain.app.list.ui

import android.content.res.Configuration
import androidx.core.view.children
import androidx.core.view.doOnPreDraw
import androidx.recyclerview.widget.RecyclerView
import com.absinthe.libchecker.domain.app.list.TRACE_APP_LIST_APPLY_UPDATE_MAIN
import com.absinthe.libchecker.domain.app.list.presentation.AppListLight
import com.absinthe.libchecker.domain.app.list.presentation.AppListUiState
import com.absinthe.libchecker.domain.app.list.presentation.appListLight
import com.absinthe.libchecker.domain.app.list.traceAppListSection
import com.absinthe.libchecker.domain.app.list.usecase.BuildAppListUpdatePlanUseCase
import com.absinthe.libchecker.ui.adapter.AppAdapter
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
  private val getLightColor: suspend (String) -> Int?,
  private val canShowLight: () -> Boolean,
  private val visibleBottom: () -> Int,
  private val showLight: (Int, Boolean) -> Unit,
  private val clearLight: () -> Unit,
  private val cancelReturnTop: () -> Unit,
  private val onCommitted: (AppListUiState.Content) -> Unit,
  private val onRowsDisplayed: (AppListUiState.Content) -> Unit,
  private val onFeedbackHandled: (Long) -> Unit = {}
) {
  private val animator = ParticleRemoveItemAnimator().apply { supportsChangeAnimations = false }
  private var submitted: AppListUiState.Content? = null
  private var visibilityVersion = 0L
  private var applied: AppListUiState.Content? = null
  private var renderJob: Job? = null
  private var lightJob: Job? = null
  private var handledRevision = 0L
  private fun lightsEnabled() = list.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT && canShowLight()

  private fun handled(revision: Long) {
    handledRevision = revision
    onFeedbackHandled(revision)
  }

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
          // The first frame may have been prepared around a restored position, not a prefix.
          previous.rows.changedRows(next.items, next.items.indices, next.rows)
        }
        adapter.bind(next.rows)
        changed.forEach { adapter.notifyItemChanged(it) }
        applied = next
        return@launch
      }

      // A superseded diff can still commit while the next plan is being computed.
      val current = adapter.items
      val displayedRows = adapter.renderState
      val lastHandled = handledRevision
      val plan = withContext(Dispatchers.Default) {
        buildPlan(current, displayedRows, next, lastHandled)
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
          val replacementPending = previous != null && next.revision > handledRevision && plan.replacementPositions.isNotEmpty() && lightsEnabled() && list.isShown
          val primary = light?.takeIf { visibility == visibilityVersion && it.shouldPlay(returning) }
          if (!replacementPending) handled(next.revision)
          fun scheduleReplacement() {
            if (!replacementPending || visibility != visibilityVersion) return
            list.doOnPreDraw {
              if (submitted?.generation == next.generation && visibility == visibilityVersion && lightsEnabled()) {
                playReplacement(next, plan.replacementPositions, primary)
              }
            }
            list.invalidate()
          }
          if (returning) {
            cancelReturnTop()
            list.post {
              if (list.adapter === adapter && applied?.generation == next.generation) {
                list.positionAtTop()
                scheduleReplacement()
              }
            }
          } else {
            scheduleReplacement()
          }
          if (!replacementPending && primary != null) playLight(primary)
        }
      }
    }
  }

  private fun pendingLight(next: AppListUiState.Content, removed: List<Int>): AppListLight? {
    val previous = applied ?: return null
    if (!lightsEnabled() || !list.isShown) return null
    val added = next.items.firstOrNull()?.packageName?.takeUnless { it in previous.backingPackageNames }
    if (added == null && removed.isEmpty()) return null
    // Measure the old layout, excluding rows obscured by the app bar or keyboard.
    return appListLight(added, list.canScrollVertically(-1), removed, visibleRange())
  }

  // onPause can run after the pager has detached this list. A preparation hint
  // needs only local bounds, not the host's IME/toolbar coordinate transform.
  fun firstVisiblePosition(): Int? = visibleRange(list.height).firstOrNull()

  private fun visibleRange(bottom: Int = visibleBottom()): IntRange {
    val visible = list.children
      .filter { it.bottom > list.paddingTop && it.top < bottom }
      .map { list.getChildAdapterPosition(it) }
      .filter { it in adapter.data.indices }
      .toList()
    return if (visible.isEmpty()) IntRange.EMPTY else visible.min()..visible.max()
  }

  private fun playReplacement(next: AppListUiState.Content, positions: List<Int>, primary: AppListLight?) {
    val visible = visibleRange()
    val targets = if (visible.isEmpty()) {
      emptyList()
    } else {
      listOfNotNull(
        positions.firstOrNull { it < visible.first },
        positions.lastOrNull { it > visible.last }
      )
    }
    if (targets.isEmpty()) {
      primary?.let(::playLight)
      handled(next.revision)
      return
    }
    lightJob?.cancel()
    lightJob = scope.launch {
      // Both edges belong to one commit. Slow icon lookup for one edge must not cancel the other.
      if (primary != null) launch { displayLight(primary) }
      val colors = targets.map { getLightColor(next.items[it].packageName) }
      if (submitted?.generation != next.generation || !lightsEnabled() || !list.isShown) return@launch
      val current = visibleRange()
      val shown = mutableSetOf<Boolean>()
      if (primary != null) shown.add(primary == AppListLight.Removal.BOTTOM)
      targets.forEachIndexed { index, position ->
        val bottom = position > current.last
        if (!current.isEmpty() && position !in current && shown.add(bottom)) {
          showLight(colors[index] ?: list.context.getColorByAttr(androidx.appcompat.R.attr.colorPrimary), bottom)
        }
      }
      handled(next.revision)
    }
  }

  private fun playLight(light: AppListLight) {
    if (!lightsEnabled()) return
    lightJob?.cancel()
    lightJob = scope.launch { displayLight(light) }
  }

  private suspend fun displayLight(light: AppListLight) {
    val color = when (light) {
      is AppListLight.Install -> {
        val accent = getLightColor(light.packageName)
        if (!list.canScrollVertically(-1) || adapter.data.firstOrNull()?.packageName != light.packageName) return
        accent ?: list.context.getColorByAttr(androidx.appcompat.R.attr.colorPrimary)
      }

      is AppListLight.Removal -> 0xFFFF555E.toInt()
    }
    if (lightsEnabled()) showLight(color, light == AppListLight.Removal.BOTTOM)
  }

  fun hideLight() {
    applied?.let { handled(it.revision) }
    visibilityVersion++
    lightJob?.cancel()
    clearLight()
  }
}
