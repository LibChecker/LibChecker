package com.absinthe.libchecker.domain.statistics.chart.repository

import com.absinthe.libchecker.domain.app.AnalysisSource

interface StatisticEvidenceRepository : StatisticAppEvidence {
  /** A detail source already includes declared permissions. Never resolve an archive by package name. */
  fun matchesAll(
    source: AnalysisSource,
    queries: Set<StatisticArtifactQuery>,
    onProgress: (Int) -> Unit = {},
    checkCancellation: () -> Unit = {}
  ): Map<StatisticArtifactQuery, Boolean>
}
