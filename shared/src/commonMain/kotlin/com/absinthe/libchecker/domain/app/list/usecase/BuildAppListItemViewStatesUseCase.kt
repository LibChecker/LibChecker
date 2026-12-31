package com.absinthe.libchecker.domain.app.list.usecase

import com.absinthe.libchecker.diagnostics.traceSuspendSection
import com.absinthe.libchecker.domain.app.list.ConcurrentRows
import com.absinthe.libchecker.domain.app.list.TRACE_APP_LIST_CREATE_ITEM_VIEW_STATES
import com.absinthe.libchecker.domain.app.list.TRACE_APP_LIST_ITEM_VIEW_STATES
import com.absinthe.libchecker.domain.app.list.TRACE_APP_LIST_PACKAGE_STATES
import com.absinthe.libchecker.domain.app.list.model.AppListEntry
import com.absinthe.libchecker.domain.app.list.model.AppListItemIconDisplay
import com.absinthe.libchecker.domain.app.list.model.AppListItemViewState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** One installation snapshot for filtering, prefetch, first layout and deferred rendering. */
interface AppListPackages {
  fun isPreinstalled(item: AppListEntry): Boolean
  fun previewIcon(name: String): AppListItemIconDisplay?
  fun canReuse(item: AppListEntry, icon: AppListItemIconDisplay): Boolean

  // The deferred pass supplies no eager rows. Resolve those only after claiming each row.
  suspend fun prepare(options: Int, eager: List<AppListEntry>): AppListRowFactory
}

fun interface AppListRowFactory {
  fun create(item: AppListEntry, pending: AppListItemIconDisplay?): AppListItemViewState
}

class BuildAppListItemViewStatesUseCase(
  private val snapshot: () -> AppListPackages
) {
  fun createPackageStateSnapshot() = snapshot()

  internal fun prepareIcons(
    items: List<AppListEntry>,
    snapshot: AppListPackages
  ): Map<String, AppListItemIconDisplay> = buildMap {
    for (item in items) {
      val name = item.packageName
      snapshot.previewIcon(name)?.let { put(name, it) }
    }
  }

  suspend operator fun invoke(request: Request): Map<String, AppListItemViewState> = withContext(Dispatchers.IO) {
    traceSuspendSection(TRACE_APP_LIST_ITEM_VIEW_STATES) {
      if (request.items.isEmpty()) return@traceSuspendSection emptyMap()
      val shared = request.sharedRows
      val factory = traceSuspendSection(TRACE_APP_LIST_PACKAGE_STATES) {
        val packages = request.packageStateSnapshot ?: snapshot()
        packages.prepare(request.options, if (shared == null) request.items else emptyList())
      }
      traceSuspendSection(TRACE_APP_LIST_CREATE_ITEM_VIEW_STATES) {
        val rows = LinkedHashMap<String, AppListItemViewState>(request.items.size)
        for (item in request.items) {
          ensureActive()
          val name = item.packageName
          // Reserve only the current row, before even resolving fallback metadata.
          // The full pass must not reserve the entire tail ahead of a viewport jump.
          val claim = if (shared != null) {
            val pending = CompletableDeferred<AppListItemViewState>()
            val existing = shared.putIfAbsent(name, pending)
            if (existing != null) {
              if (!request.skipBusy || existing.isCompleted) rows[name] = existing.await()
              continue
            }
            pending
          } else {
            null
          }
          try {
            val row = factory.create(item, request.pendingIcons[name])
            rows[name] = row
            claim?.complete(row)
          } catch (failure: Throwable) {
            claim?.completeExceptionally(failure)
            throw failure
          }
        }
        rows
      }
    }
  }

  data class Request(
    val items: List<AppListEntry>,
    val options: Int,
    val packageStateSnapshot: AppListPackages? = null,
    val pendingIcons: Map<String, AppListItemIconDisplay> = emptyMap(),
    // Only shared by the deferred pass and the viewport for a single render generation.
    val sharedRows: ConcurrentRows<CompletableDeferred<AppListItemViewState>>? = null,
    val skipBusy: Boolean = false
  )
}
