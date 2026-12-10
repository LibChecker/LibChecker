package com.absinthe.libchecker.data.app

import com.absinthe.libchecker.database.LCDao
import com.absinthe.libchecker.database.entity.FeatureUpdate
import com.absinthe.libchecker.database.entity.LCItem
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

  override suspend fun getItem(packageName: String): LCItem? {
    return dao.getItem(packageName)
  }

  override suspend fun getUninitializedFeaturePackageNames(): List<String> {
    return dao.getUninitializedFeaturePackageNames()
  }

  override suspend fun clearItems() {
    dao.deleteAllItems()
  }

  override suspend fun upsertItem(item: LCItem) {
    dao.upsert(item)
  }

  override suspend fun insertItems(items: List<LCItem>) {
    dao.insert(items)
  }

  override suspend fun updateItems(items: List<LCItem>) {
    dao.updateLCItems(items)
  }

  override suspend fun updateFeatures(updates: List<FeatureUpdate>) {
    dao.updateFeatures(updates)
  }

  override suspend fun applyPackageChanges(items: List<LCItem>, removed: List<String>) {
    dao.applyPackageChanges(items, removed)
  }

  override suspend fun deleteItemsByPackageNames(packageNames: List<String>) {
    dao.deleteLCItemsByPackageNames(packageNames)
  }
}
