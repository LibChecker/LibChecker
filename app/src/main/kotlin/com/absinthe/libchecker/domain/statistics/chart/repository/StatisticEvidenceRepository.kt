package com.absinthe.libchecker.domain.statistics.chart.repository

import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.AnalysisSource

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
