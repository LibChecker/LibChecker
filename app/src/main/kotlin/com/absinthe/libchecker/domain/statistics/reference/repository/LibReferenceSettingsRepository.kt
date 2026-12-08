package com.absinthe.libchecker.domain.statistics.reference.repository

import kotlinx.coroutines.flow.Flow

interface LibReferenceSettingsRepository {
  val appListDisplayOptions: Int
  val threshold: Int
  var options: Int
  var treemapEnabled: Boolean
  var pinchHintShown: Boolean
  val showSystemApps: Boolean
  val colorfulRuleIcon: Boolean
  val thresholdValues: Flow<Int>
  val showSystemAppsValues: Flow<Boolean>
  val colorfulRuleIconValues: Flow<Boolean>

  suspend fun setThreshold(threshold: Int)
}
