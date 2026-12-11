package com.absinthe.libchecker.domain.home.presentation

import android.content.Context
import android.graphics.drawable.BitmapDrawable
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.PERMISSION
import com.absinthe.libchecker.domain.app.repository.AppListRepository
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.home.recent.RecentVisit
import com.absinthe.libchecker.domain.home.recent.RecentVisitsRepository
import com.absinthe.libchecker.domain.home.ui.view.RecentVisitGroup
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import com.absinthe.libchecker.domain.rules.ruleChanges
import com.absinthe.libchecker.domain.statistics.reference.model.resolveReferenceIcon
import com.absinthe.libchecker.domain.statistics.reference.repository.PermissionLabelResolver
import com.absinthe.libchecker.ui.home.RecentVisitItem
import com.absinthe.libchecker.utils.extensions.dpToDimension
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import timber.log.Timber

class RecentVisitsViewModel(
  private val context: Context,
  private val repository: RecentVisitsRepository,
  private val installedApps: InstalledAppRepository,
  private val appList: AppListRepository,
  private val permissionLabels: PermissionLabelResolver,
  private val ruleCatalog: RuleCatalog,
  private val ruleSettings: RuleSettingsRepository
) : ViewModel() {
  private val apps = groupState(libraries = false)
  private val libraries = groupState(libraries = true)

  fun items(libraries: Boolean): StateFlow<RecentVisitGroup?> = if (libraries) this.libraries else apps

  @OptIn(ExperimentalCoroutinesApi::class)
  private fun groupState(libraries: Boolean): StateFlow<RecentVisitGroup?> {
    val changes = if (libraries) ruleSettings.ruleChanges else installedApps.applicationRevision
    return combine(repository.revision, changes) { _, _ -> Unit }
      .mapLatest { loadGroup(libraries) }
      .flowOn(Dispatchers.IO)
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)
  }

  fun record(visit: RecentVisit) {
    viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) { repository.record(visit) }
  }

  fun remove(visit: RecentVisit) {
    viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) { repository.remove(visit) }
  }

  fun pin(item: RecentVisitItem) {
    viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) { repository.pin(item.visit) }
  }

  private suspend fun loadGroup(libraries: Boolean): RecentVisitGroup {
    val pinned = repository.pinned(libraries)
    val recent = repository.recent(libraries).filterNot { visit -> pinned.any(visit::sameDestination) }
    return RecentVisitGroup(loadItems(pinned), loadItems(recent))
  }

  private suspend fun loadItems(visits: List<RecentVisit>): List<RecentVisitItem> {
    val result = mutableListOf<RecentVisitItem>()
    for (visit in visits) {
      runCatching {
        if (visit.isLibrary) {
          val type = requireNotNull(visit.type)
          val rule = ruleCatalog.getReferenceRule(visit.name, type)
          val iconRes = resolveReferenceIcon(visit.name, type, rule)
          val icon = context.getDrawable(iconRes) ?: continue
          val permissionLabel = if (type == PERMISSION) permissionLabels.resolve(visit.name) else null
          result += RecentVisitItem(
            visit,
            rule?.label?.takeIf { it.isNotBlank() } ?: permissionLabel?.takeIf { it.isNotBlank() } ?: visit.name,
            icon,
            tintIcon = rule?.isSimpleColorIcon == true || iconRes == R.drawable.ic_question
          )
        } else {
          val info = installedApps.getPackageInfo(visit.name)?.applicationInfo
          val app = appList.getItem(visit.name)
          if (info == null || app?.isArchived == true) {
            repository.remove(visit)
            continue
          }
          val size = context.dpToDimension(32f).roundToInt().coerceAtLeast(1)
          val icon = info.loadIcon(context.packageManager).toBitmap(size, size)
          result += RecentVisitItem(
            visit,
            app?.label ?: info.loadLabel(context.packageManager).toString(),
            BitmapDrawable(context.resources, icon),
            app
          )
        }
      }.getOrElseRecoverable { cancelled ->
        Timber.w("Could not prepare a recent visit")
      }
    }
    return result
  }
}
