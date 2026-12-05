package com.absinthe.libchecker.domain.app.detail.presentation

import android.util.SparseArray
import androidx.core.util.forEach
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.constant.AbilityType
import com.absinthe.libchecker.database.RulesRepository
import com.absinthe.libchecker.domain.app.detail.content.AppDetailComponentChips
import com.absinthe.libchecker.domain.app.detail.content.AppDetailSignatures
import com.absinthe.libchecker.domain.app.detail.model.LibStringItem
import com.absinthe.libchecker.domain.app.detail.model.LibStringItemChip
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class DetailContentState {
  private var nativeLibItemsByTab: Map<String, List<LibStringItem>> = emptyMap()
  private val nativeChipItemsByTab = mutableMapOf<NativeChipCacheKey, List<LibStringItemChip>>()

  val nativeLibTabs: MutableStateFlow<Collection<String>?> = MutableStateFlow(null)
  val nativeLibItems: MutableStateFlow<List<LibStringItemChip>?> = MutableStateFlow(null)
  val staticLibItems: MutableStateFlow<List<LibStringItemChip>?> = MutableStateFlow(null)
  val metaDataItems: MutableStateFlow<List<LibStringItemChip>?> = MutableStateFlow(null)
  val permissionsItems: MutableStateFlow<List<LibStringItemChip>?> = MutableStateFlow(null)
  val dexLibItems: MutableStateFlow<List<LibStringItemChip>?> = MutableStateFlow(null)
  val signatures: MutableStateFlow<AppDetailSignatures?> = MutableStateFlow(null)
  val componentsMap = SparseArray<MutableStateFlow<List<LibStringItemChip>?>>().apply {
    put(SERVICE, MutableStateFlow(null))
    put(ACTIVITY, MutableStateFlow(null))
    put(RECEIVER, MutableStateFlow(null))
    put(PROVIDER, MutableStateFlow(null))
  }
  val abilitiesMap = SparseArray<MutableStateFlow<List<LibStringItemChip>?>>().apply {
    put(AbilityType.PAGE, MutableStateFlow(null))
    put(AbilityType.SERVICE, MutableStateFlow(null))
    put(AbilityType.WEB, MutableStateFlow(null))
    put(AbilityType.DATA, MutableStateFlow(null))
  }

  private val processes = MutableStateFlow<Map<String, Int>>(emptyMap())
  val processesMap = processes.asStateFlow()

  suspend fun refreshRuleLabels() {
    synchronized(nativeChipItemsByTab) { nativeChipItemsByTab.clear() }
    val flows = listOf(nativeLibItems, staticLibItems, metaDataItems, permissionsItems, dexLibItems) +
      (0 until componentsMap.size()).map { componentsMap.valueAt(it) }
    flows.forEach { flow ->
      val items = flow.value ?: return@forEach
      val updated = items.map { item ->
        val rule = item.rule ?: return@map item
        item.copy(rule = RulesRepository.getRule(rule.libName, rule.libType, true))
      }
      flow.compareAndSet(items, updated)
    }
  }

  fun reset() {
    nativeLibItemsByTab = emptyMap()
    synchronized(nativeChipItemsByTab) {
      nativeChipItemsByTab.clear()
    }
    nativeLibTabs.value = null
    nativeLibItems.value = null
    staticLibItems.value = null
    metaDataItems.value = null
    permissionsItems.value = null
    dexLibItems.value = null
    signatures.value = null
    componentsMap.forEach { _, value -> value.value = null }
    abilitiesMap.forEach { _, value -> value.value = null }
    processes.value = emptyMap()
  }

  suspend fun emitNativeLibTabs(itemsByTab: Map<String, List<LibStringItem>>) {
    nativeLibItemsByTab = itemsByTab
    nativeLibTabs.emit(itemsByTab.keys)
    if (itemsByTab.isEmpty()) {
      nativeLibItems.emit(emptyList())
    }
  }

  fun nativeLibItemsFor(tab: String): List<LibStringItem>? {
    return nativeLibItemsByTab[tab]
  }

  fun cachedNativeLibItems(tab: String, sortBySize: Boolean): List<LibStringItemChip>? {
    return synchronized(nativeChipItemsByTab) {
      nativeChipItemsByTab[NativeChipCacheKey(tab, sortBySize)]
    }
  }

  fun cacheNativeLibItems(tab: String, sortBySize: Boolean, items: List<LibStringItemChip>) {
    synchronized(nativeChipItemsByTab) {
      nativeChipItemsByTab[NativeChipCacheKey(tab, sortBySize)] = items
    }
  }

  fun hasComponentsData(): Boolean {
    return componentsMap[SERVICE]?.value != null &&
      componentsMap[ACTIVITY]?.value != null &&
      componentsMap[RECEIVER]?.value != null &&
      componentsMap[PROVIDER]?.value != null
  }

  suspend fun emitComponents(
    components: AppDetailComponentChips,
    processColor: () -> Int
  ) {
    processes.value = components.processNames.associateWith { processColor() }
    emitComponentItems(components)
  }

  suspend fun emitComponentItems(components: AppDetailComponentChips) {
    componentsMap[SERVICE]?.emit(components.services)
    componentsMap[ACTIVITY]?.emit(components.activities)
    componentsMap[RECEIVER]?.emit(components.receivers)
    componentsMap[PROVIDER]?.emit(components.providers)
  }

  fun emitAbilities(abilityChips: Map<Int, List<LibStringItemChip>>) {
    abilitiesMap.forEach { type, items ->
      items.value = abilityChips[type].orEmpty()
    }
  }

  private data class NativeChipCacheKey(
    val tab: String,
    val sortBySize: Boolean
  )
}
