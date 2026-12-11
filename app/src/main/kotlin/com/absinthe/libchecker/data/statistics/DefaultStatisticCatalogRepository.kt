package com.absinthe.libchecker.data.statistics

import com.absinthe.libchecker.domain.statistics.chart.model.StatisticDefinition
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticSource
import com.absinthe.libchecker.domain.statistics.chart.repository.StatisticCatalogRepository

class DefaultStatisticCatalogRepository(
  private val builtIn: BuiltInStatisticCatalogDataSource,
  private val official: RemoteStatisticCatalogDataSource,
  private val selectionStore: StatisticSelectionStore
) : StatisticCatalogRepository {

  override suspend fun getSelectedStatistics(): List<StatisticDefinition> {
    val available = getAvailableStatistics()
    val definitionsById = available.associateBy(StatisticDefinition::id)
    return getSelectedStatisticIds(available).mapNotNull(definitionsById::get)
  }

  override fun getSelectedStatisticIds(availableStatistics: List<StatisticDefinition>): List<String> = selectionStore.getSelectedStatisticIds()
    ?: availableStatistics.filter { it.source == StatisticSource.BUILTIN }.map(StatisticDefinition::id).also {
      selectionStore.setSelectedStatisticIds(it)
    }

  override suspend fun getAvailableStatistics(): List<StatisticDefinition> {
    return merge(builtIn.getStatistics(), official.getCachedStatistics())
  }

  override suspend fun refreshAvailableStatistics(): List<StatisticDefinition>? {
    val officialStatistics = official.refreshStatistics() ?: return null
    return merge(builtIn.getStatistics(), officialStatistics)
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
