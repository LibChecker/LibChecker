package com.absinthe.libchecker.domain.app.sync

import com.absinthe.libchecker.domain.app.model.PackageChangeState

internal class AppListChangeRequestQueue {
  private val pending = linkedMapOf<String, PackageChangeState>()
  private var generation = 0
  private var deferred: ChangeRequest? = null

  @Synchronized
  fun start(change: PackageChangeState?, defer: Boolean): ChangeRequest? {
    if (change != null) pending[change.packageName] = change
    val request = ChangeRequest(
      forceUpdate = change == null || deferred?.forceUpdate == true,
      generation = ++generation
    )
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
  fun buildSyncRequest(request: ChangeRequest): SyncAppListChangesUseCase.Request? {
    if (!isCurrent(request)) return null
    return if (request.forceUpdate) {
      SyncAppListChangesUseCase.Request.RefreshAll
    } else {
      SyncAppListChangesUseCase.Request.ApplyPackageChanges(pending.values.toList())
    }
  }

  @Synchronized
  fun consumeSyncedRequest(request: ChangeRequest) {
    // Every enqueue advances the generation under the same lock.
    if (isCurrent(request)) pending.clear()
  }

  class ChangeRequest internal constructor(
    val forceUpdate: Boolean,
    val generation: Int
  )
}
