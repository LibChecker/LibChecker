package com.absinthe.libchecker.domain.statistics.reference.usecase

import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.repository.AppListRepository
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import com.absinthe.libchecker.domain.statistics.reference.repository.LibReferenceSettingsRepository
import com.absinthe.libchecker.domain.statistics.reference.usecase.GetNativeLibraryCompanionsUseCase.Membership
import com.absinthe.libchecker.domain.statistics.reference.usecase.GetNativeLibraryCompanionsUseCase.Request
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import timber.log.Timber

/** Room supplies display metadata, never negative membership evidence. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class ObserveNativeReferenceAppsUseCase(
  private val scanner: GetNativeLibraryCompanionsUseCase,
  private val resolve: ResolveNativeReferenceItemsUseCase,
  private val rules: RuleCatalog,
  private val ruleSettings: RuleSettingsRepository
) {
  data class Inputs(val revision: Long, val system: Boolean, val version: Int?)

  class Snapshot(val inputs: Inputs, val membership: Membership?, val items: List<LCItem>)

  fun isCurrent(inputs: Inputs, system: Boolean) = inputs.revision == scanner.revision.value &&
    inputs.system == system && inputs.version == ruleSettings.activeRuleVersion.value

  operator fun invoke(
    name: String,
    known: List<String>?,
    appList: AppListRepository,
    settings: LibReferenceSettingsRepository
  ): Flow<Snapshot> = combine(scanner.revision, settings.showSystemAppsValues, ruleSettings.activeRuleVersion, ::Inputs)
    .distinctUntilChanged()
    .flatMapLatest { inputs ->
      // Keep the existing targeted query for marked references. Unknown libraries
      // need a verified cohort even if every hinted row is missing or outdated.
      if (known != null && rules.getReferenceRule(name, NATIVE) != null) {
        flow {
          val items = appList.getItemsByPackageNames(known.toSet())
          emit(Snapshot(inputs, null, if (inputs.system) items else items.filterNot { it.isSystem }))
        }
      } else {
        val membership = scanner.membership(Request(name, inputs.system))
        val stored = if (known == null) appList.items else flow { emit(appList.getItemsByPackageNames(membership.libraryPackages)) }
        rows(inputs, membership, stored)
      }
    }
    .flowOn(Dispatchers.IO)

  internal fun rows(inputs: Inputs, membership: Membership, stored: Flow<List<LCItem>>): Flow<Snapshot> = stored
    .catch { failure ->
      if (failure !is Exception || failure is CancellationException) throw failure
      Timber.w(failure)
      emit(emptyList())
    }
    .map { rows -> rows.filter { it.packageName in membership.libraryPackages && membership.current(it) } }
    .distinctUntilChanged()
    .mapLatest { rows -> Snapshot(inputs, membership, resolve(membership, membership.libraryPackages, rows)) }
}
