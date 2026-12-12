package com.absinthe.libchecker.domain.app.list.usecase

import android.content.Context
import android.content.pm.PackageInfo
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.list.TRACE_APP_LIST_CREATE_ITEM_VIEW_STATES
import com.absinthe.libchecker.domain.app.list.TRACE_APP_LIST_ITEM_VIEW_STATES
import com.absinthe.libchecker.domain.app.list.TRACE_APP_LIST_PACKAGE_STATES
import com.absinthe.libchecker.domain.app.list.model.AppListItemIconDisplay
import com.absinthe.libchecker.domain.app.list.model.AppListItemViewState
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.utils.traceSuspendSection
import java.util.concurrent.ConcurrentMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class BuildAppListItemViewStatesUseCase(
  private val context: Context,
  private val getAppListPackageStatesUseCase: GetAppListPackageStatesUseCase,
  private val installedAppRepository: InstalledAppRepository,
  private val createIcon: (String, PackageInfo) -> AppListItemIconDisplay? = { name, info ->
    AppListItemIconDisplay.create(context, name, info)
  }
) {

  fun createPackageStateSnapshot(): GetAppListPackageStatesUseCase.PackageStateSnapshot {
    return getAppListPackageStatesUseCase.createSnapshot()
  }

  internal fun prepareIcons(
    items: List<LCItem>,
    snapshot: GetAppListPackageStatesUseCase.PackageStateSnapshot
  ): Map<String, AppListItemIconDisplay> = buildMap {
    for (item in items) {
      val name = item.packageName
      val info = snapshot.packageInfo(name) ?: continue
      if (info.applicationInfo == null) continue
      createIcon(name, info)?.let { put(name, it) }
    }
  }

  suspend operator fun invoke(request: Request): Map<String, AppListItemViewState> = withContext(Dispatchers.IO) {
    traceSuspendSection(TRACE_APP_LIST_ITEM_VIEW_STATES) {
      val shared = request.sharedRows
      val packageStates = if (shared == null) {
        traceSuspendSection(TRACE_APP_LIST_PACKAGE_STATES) {
          getAppListPackageStatesUseCase(request.items, request.packageStateSnapshot)
        }
      } else {
        null
      }
      val apexPackageNames = installedAppRepository.getApexPackageNames()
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
            val state = packageStates?.getValue(name)
              ?: requireNotNull(request.packageStateSnapshot).state(name, installedAppRepository)
            val icon = state.packageInfo?.let { info ->
              request.pendingIcons[name]?.takeIf { it.packageInfo === info } ?: createIcon(name, info)
            }
            val row = AppListItemViewState.create(
              context = context,
              item = item,
              packageState = state,
              icon = icon,
              options = request.options,
              isApexPackage = item.packageName in apexPackageNames
            )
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
    val items: List<LCItem>,
    val options: Int,
    val packageStateSnapshot: GetAppListPackageStatesUseCase.PackageStateSnapshot? = null,
    val pendingIcons: Map<String, AppListItemIconDisplay> = emptyMap(),
    // Only shared by the deferred pass and the viewport for a single render generation.
    val sharedRows: ConcurrentMap<String, CompletableDeferred<AppListItemViewState>>? = null,
    val skipBusy: Boolean = false
  )
}
