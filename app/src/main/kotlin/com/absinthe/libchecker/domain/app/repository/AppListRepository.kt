package com.absinthe.libchecker.domain.app.repository

import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.feature.FeatureUpdate
import kotlinx.coroutines.flow.Flow

interface AppListRepository : AppListSource {

  override val items: Flow<List<LCItem>>

  suspend fun hasItems(): Boolean

  suspend fun getItems(): List<LCItem>

  suspend fun getItemsByPackageNames(names: Set<String>): List<LCItem>

  suspend fun getItem(packageName: String): LCItem?

  suspend fun getUninitializedFeaturePackageNames(): List<String>

  suspend fun replaceItems(items: List<LCItem>)

  suspend fun upsertItem(item: LCItem)

  suspend fun applyFullRefresh(added: List<LCItem>, removed: List<String>, updated: List<LCItem>)

  suspend fun updateFeatures(updates: List<FeatureUpdate>)

  suspend fun applyPackageChanges(items: List<LCItem>, removed: List<String>)
}
