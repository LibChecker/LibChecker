package com.absinthe.libchecker.domain.app.detail.presentation

import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.PERMISSION
import com.absinthe.libchecker.annotation.isComponentType
import com.absinthe.libchecker.domain.app.detail.model.LibStringItemChip
import com.absinthe.libchecker.domain.app.repository.AppDetailSettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

const val MODE_SORT_BY_SIZE = 0
const val MODE_SORT_BY_LIB = 1

class DetailFilterController(
  private val appDetailSettingsRepository: AppDetailSettingsRepository
) {
  private val filters = MutableStateFlow(defaults())
  val state = filters.asStateFlow()
  private val counts = MutableStateFlow<Map<Int, Int>>(emptyMap())
  val itemCounts = counts.asStateFlow()

  private fun defaults() = DetailFilterState(appDetailSettingsRepository.sortMode, appDetailSettingsRepository.processMode)

  fun reset(restored: DetailFilterState? = null) {
    restoreWithCurrentPreferences(restored)
    counts.value = emptyMap()
  }

  fun restoreWithCurrentPreferences(restored: DetailFilterState? = filters.value) {
    val current = defaults()
    filters.value = current.copy(
      query = restored?.query.orEmpty(),
      process = restored?.process.takeIf { current.processMode },
      onlyNotGranted = restored?.onlyNotGranted == true
    )
  }

  fun updateCount(type: Int, count: Int) {
    counts.update { it + (type to count) }
  }

  fun search(query: String) {
    filters.update { it.copy(query = query) }
  }

  fun select(type: Int, value: String?) {
    filters.update {
      when {
        type == PERMISSION -> it.copy(onlyNotGranted = value != null)
        isComponentType(type) && it.processMode -> it.copy(process = value)
        else -> it
      }
    }
  }

  fun toggleProcessMode() {
    val enabled = !filters.value.processMode
    appDetailSettingsRepository.setProcessMode(enabled)
    filters.update { it.copy(processMode = enabled, process = null) }
  }

  fun toggleSortMode() {
    val mode = if (filters.value.sortMode == MODE_SORT_BY_LIB) MODE_SORT_BY_SIZE else MODE_SORT_BY_LIB
    appDetailSettingsRepository.setSortMode(mode)
    filters.update { it.copy(sortMode = mode) }
  }

  fun filterAndSort(
    items: List<LibStringItemChip>,
    @LibType type: Int,
    state: DetailFilterState
  ): List<LibStringItemChip> {
    val filter = state.forTab(type)
    val matches = items.asSequence().filter { row ->
      val item = row.item
      (filter.process == null || item.process == filter.process) &&
        (!filter.onlyNotGranted || item.size == 0L) &&
        (filter.query.isEmpty() || item.name.contains(filter.query, true) || item.source?.contains(filter.query, true) == true)
    }.toList()
    return if (filter.sortMode == MODE_SORT_BY_LIB) {
      if (type == NATIVE) {
        matches.sortedByDescending { it.item.size }
      } else {
        matches.sortedByDescending { it.item.name }
      }
    } else {
      matches.sortedWith(compareByDescending<LibStringItemChip> { it.rule != null }.thenBy { it.item.name })
    }
  }

  fun buildProcessFilterData(
    @LibType type: Int,
    componentProcessesMap: Map<String, Int>,
    hasDeniedPermissions: Boolean,
    permissionNotGrantedLabel: String,
    permissionNotGrantedColor: Int
  ): DetailProcessFilterData {
    val hasNonGrantedPermissions = type == PERMISSION && hasDeniedPermissions
    val processMap = when {
      isComponentType(type) -> componentProcessesMap
      hasNonGrantedPermissions -> mapOf(permissionNotGrantedLabel to permissionNotGrantedColor)
      else -> emptyMap()
    }
    return DetailProcessFilterData(
      processMap = processMap,
      processToolIconVisible = processMap.isNotEmpty() && !hasNonGrantedPermissions
    )
  }
}

data class DetailProcessFilterData(
  val processMap: Map<String, Int>,
  val processToolIconVisible: Boolean
)
