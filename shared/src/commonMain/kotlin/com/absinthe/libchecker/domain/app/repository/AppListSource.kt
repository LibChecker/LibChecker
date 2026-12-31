package com.absinthe.libchecker.domain.app.repository

import com.absinthe.libchecker.domain.app.list.model.AppListEntry
import kotlinx.coroutines.flow.Flow

interface AppListSource {
  val items: Flow<List<AppListEntry>>
}
