package com.absinthe.libchecker.domain.statistics.chart.repository

import com.absinthe.libchecker.domain.app.list.model.AppListEntry

/** A batch contains only established answers: absent keys are unreadable, never negative evidence. */
interface StatisticAppEvidence {

  /** Bind every stage to the same installation, even across a concurrent package update. */
  fun matchesAll(
    item: AppListEntry,
    queries: Set<StatisticArtifactQuery>,
    checkCancellation: () -> Unit = {}
  ): Map<StatisticArtifactQuery, Boolean>
}
