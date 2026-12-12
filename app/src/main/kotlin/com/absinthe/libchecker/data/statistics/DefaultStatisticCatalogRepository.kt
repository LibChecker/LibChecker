package com.absinthe.libchecker.data.statistics

import com.absinthe.libchecker.domain.statistics.chart.model.StatisticDefinition
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticSource
import com.absinthe.libchecker.domain.statistics.chart.repository.StatisticCatalogRepository
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class DefaultStatisticCatalogRepository(
  private val builtIn: BuiltInStatisticCatalogDataSource,
  private val official: RemoteStatisticCatalogDataSource,
  private val selectionStore: StatisticSelectionStore
) : StatisticCatalogRepository {

  private val builtInMutex = Mutex()
  private var builtIns: List<StatisticDefinition>? = null

  private suspend fun builtInStatistics(): List<StatisticDefinition> = builtInMutex.withLock {
    builtIns ?: builtIn.getStatistics().also { builtIns = it }
  }

  override suspend fun getSelectedStatistics(): List<StatisticDefinition> {
    val local = builtInStatistics()
    val ids = getSelectedStatisticIds(local)
    // The validated official catalog can only supply IDs in its own namespace.
    val available = if (ids.any { it.startsWith("official.") }) merge(local, official.getCachedStatistics()) else local
    return ids.mapNotNull(available.associateBy(StatisticDefinition::id)::get)
  }

  override fun getSelectedStatisticIds(availableStatistics: List<StatisticDefinition>): List<String> = selectionStore.getSelectedStatisticIds()
    ?: availableStatistics.filter { it.source == StatisticSource.BUILTIN }.map(StatisticDefinition::id).also {
      selectionStore.setSelectedStatisticIds(it)
    }

  override suspend fun getAvailableStatistics(): List<StatisticDefinition> {
    return merge(builtInStatistics(), official.getCachedStatistics())
  }

  override suspend fun refreshAvailableStatistics(): List<StatisticDefinition>? {
    val officialStatistics = official.refreshStatistics() ?: return null
    return merge(builtInStatistics(), officialStatistics)
  }

  override fun setSelectedStatisticIds(ids: List<String>) {
    selectionStore.setSelectedStatisticIds(ids.distinct())
  }

  private fun merge(
    builtInStatistics: List<StatisticDefinition>,
    officialStatistics: List<StatisticDefinition>
  ): List<StatisticDefinition> {
    return (builtInStatistics + officialStatistics).distinctBy { it.id }
  }
}
