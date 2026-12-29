package com.absinthe.libchecker.data.app

import com.absinthe.libchecker.database.LCDao
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.feature.FeatureUpdate
import com.absinthe.libchecker.domain.app.repository.AppListRepository
import kotlinx.coroutines.flow.Flow

class LocalAppListRepository(
  private val dao: LCDao
) : AppListRepository {

  override val items: Flow<List<LCItem>> = dao.getItemsFlow()

  override suspend fun hasItems(): Boolean = dao.hasItems()

  override suspend fun getItems(): List<LCItem> {
    return dao.getItems()
  }

  override suspend fun getItemsByPackageNames(names: Set<String>): List<LCItem> = dao.getItemsByPackageNames(names)

  override suspend fun getItem(packageName: String): LCItem? {
    return dao.getItem(packageName)
  }

  override suspend fun getUninitializedFeaturePackageNames(): List<String> {
    return dao.getUninitializedFeaturePackageNames()
  }

  override suspend fun replaceItems(items: List<LCItem>) {
    dao.replaceItems(items)
  }

  override suspend fun upsertItem(item: LCItem) {
    dao.upsert(item)
  }

  override suspend fun applyFullRefresh(added: List<LCItem>, removed: List<String>, updated: List<LCItem>) {
    dao.applyFullRefresh(added, removed, updated)
  }

  override suspend fun updateFeatures(updates: List<FeatureUpdate>) {
    dao.updateFeatures(updates)
  }

  override suspend fun applyPackageChanges(items: List<LCItem>, removed: List<String>) {
    dao.applyPackageChanges(items, removed)
  }
}
