package com.absinthe.libchecker.domain.app.sync

import com.absinthe.libchecker.domain.app.model.PackageChangeState

internal class AppListChangeRequestQueue {
  private val pending = linkedMapOf<String, PackageChangeState>()
  private var refreshAll = false
  private var generation = 0
  private var deferred: ChangeRequest? = null

  @Synchronized
  fun start(change: PackageChangeState?, defer: Boolean): ChangeRequest? {
    if (change != null) pending[change.packageName] = change
    if (change == null) refreshAll = true
    val request = ChangeRequest(++generation)
    deferred = if (defer) request else null
    return if (defer) null else request
  }

  @Synchronized
  fun takeDeferred(): ChangeRequest? {
    val request = deferred
    deferred = null
    return request
  }

  @Synchronized
  fun isCurrent(request: ChangeRequest): Boolean = generation == request.generation

  @Synchronized
  fun buildSyncRequests(request: ChangeRequest): List<SyncAppListChangesUseCase.Request> {
    if (!isCurrent(request)) return emptyList()
    return buildList {
      // A same-version replacement can be invisible to the full scan's version comparison.
      if (pending.isNotEmpty()) add(SyncAppListChangesUseCase.Request.ApplyPackageChanges(pending.values.toList()))
      if (refreshAll) add(SyncAppListChangesUseCase.Request.RefreshAll)
    }
  }

  @Synchronized
  fun consumeSyncedRequest(request: ChangeRequest) {
    // Every enqueue advances the generation under the same lock.
    if (isCurrent(request)) {
      pending.clear()
      refreshAll = false
    }
  }

  class ChangeRequest internal constructor(val generation: Int)
}
