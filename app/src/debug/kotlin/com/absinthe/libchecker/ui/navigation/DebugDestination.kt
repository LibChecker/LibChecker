package com.absinthe.libchecker.ui.navigation

import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.absinthe.libchecker.domain.about.ui.AboutFragment
import com.absinthe.libchecker.domain.app.detail.navigation.DetailTabNavigation
import com.absinthe.libchecker.domain.app.detail.presentation.DetailTabUiState
import com.absinthe.libchecker.domain.app.detail.ui.ApkDetailActivity
import com.absinthe.libchecker.domain.app.detail.ui.AppDetailActivity
import com.absinthe.libchecker.domain.app.detail.ui.base.BaseDetailFragment
import com.absinthe.libchecker.domain.app.detail.ui.base.EXTRA_TYPE
import com.absinthe.libchecker.domain.app.detail.ui.dialog.LibDetailDialogFragment
import com.absinthe.libchecker.domain.app.detail.ui.dialog.PermissionDetailDialogFragment
import com.absinthe.libchecker.domain.app.list.ui.AppListFragment
import com.absinthe.libchecker.domain.settings.ui.AppearanceSettingsFragment
import com.absinthe.libchecker.domain.settings.ui.SettingsContainerFragment
import com.absinthe.libchecker.domain.settings.ui.SettingsFragment
import com.absinthe.libchecker.domain.snapshot.comparison.ui.ComparisonActivity
import com.absinthe.libchecker.domain.snapshot.detail.ui.SnapshotDetailActivity
import com.absinthe.libchecker.domain.snapshot.list.ui.SnapshotFragment
import com.absinthe.libchecker.domain.snapshot.track.ui.TrackActivity
import com.absinthe.libchecker.domain.statistics.chart.ui.ChartFragment
import com.absinthe.libchecker.domain.statistics.reference.ui.LibReferenceActivity
import com.absinthe.libchecker.domain.statistics.reference.ui.LibReferenceFragment
import kotlinx.coroutines.delay

private inline fun <reified F : Fragment> FragmentActivity.current() = supportFragmentManager.fragments.filterIsInstance<F>().firstOrNull { it.isResumed && it.isVisible }

internal suspend fun FragmentActivity.awaitDestination(route: DebugRoute, currentRequest: () -> Boolean): String {
  val progress = DestinationProgress(route)
  try {
    while (currentRequest()) {
      if (progress.interrupted) return "state=error reason=interrupted"
      if (lifecycle.currentState == Lifecycle.State.RESUMED && !supportFragmentManager.isStateSaved) {
        progress.inspect(this)?.let { return it }
      }
      // Sample committed UI state only during an explicit debug request.
      delay(50)
    }
    return "state=error reason=unavailable"
  } finally {
    progress.detach()
  }
}

private class DestinationProgress(private val route: DebugRoute) : DefaultLifecycleObserver {
  private var requested = false
  private var previewLifecycle: Lifecycle? = null
  var interrupted = false
    private set

  // Temporary filters and baselines expire on pause, even if the host intent survives.
  private fun watchPreview(fragment: Fragment) {
    previewLifecycle = fragment.viewLifecycleOwner.lifecycle
    previewLifecycle?.addObserver(this)
  }

  override fun onPause(owner: LifecycleOwner) {
    interrupted = true
  }

  fun detach() {
    previewLifecycle?.removeObserver(this)
  }

  fun inspect(host: FragmentActivity): String? = when (route.page) {
    "detail" -> detail(host as AppDetailActivity)

    "reference" -> (host as LibReferenceActivity).displayedAppCount?.let { "state=ready count=$it" }

    "apps" -> host.current<AppListFragment>()?.let { "state=visible" }

    "snapshot" -> host.current<SnapshotFragment>()?.let(::snapshot)

    "history" -> history(host as ComparisonActivity)

    "change" -> (host as SnapshotDetailActivity).displayedPackage?.let {
      if (it == route.pkg) "state=ready" else "state=error reason=package_mismatch"
    }

    "track" -> (host as TrackActivity).let {
      if (it.loadFailed) "state=error reason=load_failed" else it.displayedTrackCount?.let { count -> "state=ready count=$count" }
    }

    "apk" -> (host as ApkDetailActivity).current<BaseDetailFragment<*>>()?.committedPage?.let {
      when {
        it.ready -> "state=ready apkPackage=${host.analyzedPackage} count=${it.rows.size}"
        it.status == DetailTabUiState.Status.FAILED -> "state=error reason=load_failed"
        else -> null
      }
    }

    "settings" -> host.current<SettingsContainerFragment>()?.let(::settings)

    "statistics" -> host.current<LibReferenceFragment>()?.let(::statistics)

    "chart" -> host.current<ChartFragment>()?.let(::chart)

    else -> "state=error reason=unsupported"
  }

  private fun snapshot(fragment: SnapshotFragment): String? {
    val timestamp = route.from?.toLong() ?: return "state=visible"
    if (!requested) {
      requested = true
      watchPreview(fragment)
      fragment.preview(timestamp)
    }
    val displayed = fragment.displayedSnapshot ?: return null
    if (displayed.comparisonFailed || displayed.timestamp != timestamp) return "state=error reason=comparison_failed"
    return "state=ready count=${displayed.rows?.items?.size}"
  }

  private fun history(host: ComparisonActivity): String? {
    if (!requested) {
      requested = true
      host.compareSnapshots(checkNotNull(route.from).toLong(), checkNotNull(route.to).toLong())
    }
    if (host.comparisonIdle) return "state=error reason=comparison_failed"
    return host.displayedDiffCount?.let { "state=ready count=$it" }
  }

  private fun settings(container: SettingsContainerFragment): String? {
    val manager = container.childFragmentManager
    if (manager.isStateSaved) return null
    val page = manager.fragments.firstOrNull { it.isResumed && it.isVisible } ?: return null
    val target = when (route.tab) {
      "about" -> AboutFragment::class.java
      "appearance" -> AppearanceSettingsFragment::class.java
      else -> SettingsFragment::class.java
    }
    if (target.isInstance(page)) return "state=visible"
    if (!requested) {
      if (page !is SettingsFragment) {
        manager.popBackStackImmediate()
      } else {
        requested = true
        if (route.tab == "about") container.openAbout() else container.openAppearance()
      }
    }
    return null
  }

  private fun statistics(fragment: LibReferenceFragment): String? {
    if (!requested) {
      requested = true
      route.category?.option?.let {
        watchPreview(fragment)
        fragment.previewOptions(it)
      }
    }
    if (fragment.loadFailed) return "state=error reason=load_failed"
    return fragment.displayedCount?.let { "state=ready count=$it" }
  }

  private fun chart(fragment: ChartFragment): String? {
    val tab = route.tab
    val model = fragment.viewModel
    if (tab != null && !requested) {
      val available = model.statisticSelectorPlan.value.visibleStatistics
      if (available.isEmpty()) return null
      if (available.none { it.id == tab }) {
        if (model.featureInitializationPending) return null
        return "state=error reason=chart_unavailable available=${available.joinToString(",") { it.id }}"
      }
      requested = true
      model.selectStatistic(tab)
    }
    val rendered = fragment.renderedStatisticId ?: return null
    if (tab != null && rendered != tab) return null
    return "state=ready chart=$rendered"
  }

  private fun detail(host: AppDetailActivity): String? {
    val fragment = host.current<BaseDetailFragment<*>>() ?: return null
    val page = fragment.committedPage ?: return null
    val type = fragment.requireArguments().getInt(EXTRA_TYPE)
    val state = host.currentPage() ?: return null
    if (state.source != route.pkg) return null
    if (route.category != null && type != route.category.type) {
      if (state.navigation.selectedType == route.category.type) return null
      return "state=error reason=tab_unavailable"
    }
    if (page.status == DetailTabUiState.Status.FAILED) return "state=error reason=load_failed"
    if (!page.ready || state.navigation.pending != null) return null
    val ready = "state=ready type=$type count=${page.rows.size}"
    val name = route.item ?: return ready
    val target = DetailTabNavigation.fromReference(state.source, type, name).pending?.name
    if (state.navigation.highlights[type] != target) return "state=error reason=item_not_found"
    if (route.open == null) return "$ready item=found"
    val manager = fragment.childFragmentManager
    if (manager.isStateSaved) return null
    if (!requested) {
      if (manager.fragments.any { it is DialogFragment }) return "state=error reason=dialog_busy"
      val row = page.rows.singleOrNull { it.item.name == target } ?: return "state=error reason=ambiguous_item"
      requested = true
      fragment.openLibDetailDialog(row)
    }
    val dialog = manager.fragments.firstOrNull { it is LibDetailDialogFragment || it is PermissionDetailDialogFragment }
    return if (dialog is DialogFragment && dialog.dialog?.isShowing == true) "$ready item=found dialog=info" else null
  }
}
