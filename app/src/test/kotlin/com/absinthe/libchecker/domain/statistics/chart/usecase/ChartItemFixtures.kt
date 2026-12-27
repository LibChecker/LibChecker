package com.absinthe.libchecker.domain.statistics.chart.usecase

import com.absinthe.libchecker.database.entity.LCItem

internal fun chartItem(
  packageName: String,
  targetApi: Int = 35,
  isSystem: Boolean = false,
  features: Int = 0
) = LCItem(
  packageName = packageName,
  label = packageName,
  versionName = "1",
  versionCode = 1,
  installedTime = 0,
  lastUpdatedTime = 0,
  isSystem = isSystem,
  abi = 0,
  features = features,
  targetApi = targetApi.toShort(),
  variant = 0
)
