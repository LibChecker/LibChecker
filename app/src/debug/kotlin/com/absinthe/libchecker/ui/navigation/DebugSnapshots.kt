package com.absinthe.libchecker.ui.navigation

import android.app.Activity
import android.content.Intent
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotDiffsUseCase
import com.absinthe.libchecker.domain.snapshot.detail.ui.saveSnapshotDetail
import com.absinthe.libchecker.domain.snapshot.detail.ui.snapshotDetailIntent
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDiffCache
import org.koin.android.ext.android.get
import timber.log.Timber

internal data class PreparedRoute(val route: DebugRoute, val intent: Intent? = null, val failure: String? = null)

internal suspend fun Activity.prepareComparison(route: DebugRoute, id: String): PreparedRoute {
  val repository = get<SnapshotRepository>()
  val revision = SnapshotDiffCache.inputRevisions.value
  val times = repository.getTimeStamps().map { it.timestamp }.filter { it > 0 }.sortedDescending()
  if (route.from == null) {
    if (times.isEmpty()) Timber.i("LC_NAV id=%s timestamps=none", id)
    times.chunked(50).forEach { Timber.i("LC_NAV id=%s timestamps=%s", id, it.joinToString(",")) }
    return PreparedRoute(route)
  }
  val from = if (route.from == "latest") times.firstOrNull() else route.from.toLong()
  val to = route.to?.toLong()
  if (from == null || from !in times || (to != null && to !in times)) {
    return PreparedRoute(route, failure = "snapshot_not_found")
  }
  val resolved = route.copy(from = from.toString())
  if (route.pkg == null) return PreparedRoute(if (to == null) resolved else resolved.copy(page = "history"))
  val rows = get<CompareSnapshotDiffsUseCase>()(from, to, onlyPackage = route.pkg) {}
    ?: return PreparedRoute(route, failure = "comparison_failed")
  if (SnapshotDiffCache.inputRevisions.value != revision) return PreparedRoute(route, failure = "snapshot_changed")
  val row = rows.singleOrNull { it.packageName == route.pkg }
    ?: return PreparedRoute(route, failure = "no_change")
  val payload = saveSnapshotDetail(row)
  if (SnapshotDiffCache.inputRevisions.value != revision) return PreparedRoute(route, failure = "snapshot_changed")
  return PreparedRoute(resolved.copy(page = "change"), snapshotDetailIntent(this, payload))
}
