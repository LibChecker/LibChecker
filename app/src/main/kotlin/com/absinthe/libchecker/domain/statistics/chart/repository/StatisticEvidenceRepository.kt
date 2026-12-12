package com.absinthe.libchecker.domain.statistics.chart.repository

import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticDexClassQuery
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticManifestAttributeQuery

/** A batch contains only established answers: absent keys are unreadable, never negative evidence. */
interface StatisticEvidenceRepository {

  /** Bind every stage to the same installation, even across a concurrent package update. */
  fun matchesAll(
    item: LCItem,
    queries: Set<StatisticArtifactQuery>,
    checkCancellation: () -> Unit = {}
  ): Map<StatisticArtifactQuery, Boolean>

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
