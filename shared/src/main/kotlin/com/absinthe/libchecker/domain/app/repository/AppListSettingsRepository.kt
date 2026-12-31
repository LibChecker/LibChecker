package com.absinthe.libchecker.domain.app.repository

import kotlinx.coroutines.flow.Flow

interface AppListSettingsRepository {
  val displayOptions: Int
  val itemDisplayOptions: Int
  val colorfulRuleIcon: Boolean
  val displayOptionsValues: Flow<Int>
  val itemDisplayOptionsValues: Flow<Int>

  fun setDisplayOptions(options: Int)
  fun setItemDisplayOptions(options: Int)
}
