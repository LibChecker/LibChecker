package com.absinthe.libchecker.domain.statistics.chart.repository

import com.absinthe.libchecker.domain.statistics.chart.model.StatisticDexClassQuery
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticManifestAttributeQuery

sealed interface StatisticArtifactQuery {

  data class NativeLibrary(val name: String) : StatisticArtifactQuery

  data class DexClasses(val queries: List<StatisticDexClassQuery>) : StatisticArtifactQuery

  data class ArchiveEntries(val names: List<String>) : StatisticArtifactQuery

  data class RequestedPermissions(val names: List<String>) : StatisticArtifactQuery

  data class ApplicationIconTraits(val names: List<String>) : StatisticArtifactQuery

  data class ManifestReceiverActions(val actions: List<String>) : StatisticArtifactQuery

  data class ManifestAttribute(val query: StatisticManifestAttributeQuery) : StatisticArtifactQuery
}
