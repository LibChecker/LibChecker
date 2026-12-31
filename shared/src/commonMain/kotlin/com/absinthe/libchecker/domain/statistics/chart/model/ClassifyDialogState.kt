package com.absinthe.libchecker.domain.statistics.chart.model

import com.absinthe.libchecker.domain.app.list.model.AppListEntry
import com.absinthe.libchecker.domain.app.list.model.AppListItemViewState

data class ClassifyDialogState(
  val title: String,
  val subtitle: String?,
  val items: List<AppListEntry>,
  val itemViewStates: Map<String, AppListItemViewState>,
  val itemChips: Map<String, List<String>> = emptyMap(),
  val androidVersion: AndroidVersionLabelDisplayData?
)

data class AndroidVersionLabelDisplayData(
  val apiLevel: Int,
  val text: String,
  val contentDescription: String = text
)

sealed interface ClassifyDialogAction {
  data class OpenApp(
    val item: AppListEntry
  ) : ClassifyDialogAction
}
