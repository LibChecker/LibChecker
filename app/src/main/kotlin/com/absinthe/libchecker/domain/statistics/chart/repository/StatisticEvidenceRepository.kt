package com.absinthe.libchecker.domain.statistics.chart.repository

import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticDexClassQuery
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticManifestAttributeQuery

interface StatisticEvidenceRepository {

  fun matches(packageName: String, query: StatisticArtifactQuery): Boolean

  fun matchesAll(
    packageName: String,
    queries: Set<StatisticArtifactQuery>
  ): Map<StatisticArtifactQuery, Boolean> {
    return queries.associateWith { query -> matches(packageName, query) }
  }

  fun matchesAll(
    packageName: String,
    queries: Set<StatisticArtifactQuery>,
    checkCancellation: () -> Unit
  ): Map<StatisticArtifactQuery, Boolean> {
    checkCancellation()
    return matchesAll(packageName, queries).also { checkCancellation() }
  }

  /** A detail source already includes declared permissions. Never resolve an archive by package name. */
  fun matchesAll(
    source: AnalysisSource,
    queries: Set<StatisticArtifactQuery>,
    onProgress: (Int) -> Unit = {},
    checkCancellation: () -> Unit = {}
  ): Map<StatisticArtifactQuery, Boolean>
}

sealed interface StatisticArtifactQuery {

  data class NativeLibrary(val name: String) : StatisticArtifactQuery

  data class DexClasses(val queries: List<StatisticDexClassQuery>) : StatisticArtifactQuery

  data class ArchiveEntries(val names: List<String>) : StatisticArtifactQuery

  data class RequestedPermissions(val names: List<String>) : StatisticArtifactQuery

  data class ApplicationIconTraits(val names: List<String>) : StatisticArtifactQuery

  data class ManifestReceiverActions(val actions: List<String>) : StatisticArtifactQuery

  data class ManifestAttribute(val query: StatisticManifestAttributeQuery) : StatisticArtifactQuery
}
