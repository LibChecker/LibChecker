package com.absinthe.libchecker.domain.statistics.chart.repository

import com.absinthe.libchecker.domain.statistics.chart.model.StatisticDefinition

interface StatisticCatalogRepository {
  suspend fun getSelectedStatistics(): List<StatisticDefinition>

  fun getSelectedStatisticIds(availableStatistics: List<StatisticDefinition>): List<String>

  suspend fun getAvailableStatistics(): List<StatisticDefinition>

  suspend fun refreshAvailableStatistics(): List<StatisticDefinition>?

  fun setSelectedStatisticIds(ids: List<String>)
}
