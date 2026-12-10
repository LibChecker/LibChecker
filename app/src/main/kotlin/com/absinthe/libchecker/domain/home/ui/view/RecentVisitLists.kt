package com.absinthe.libchecker.domain.home.ui.view

import com.absinthe.libchecker.ui.home.RecentVisitItem

data class RecentVisitLists(
  val apps: RecentVisitGroup,
  val libraries: RecentVisitGroup
)

data class RecentVisitGroup(
  val pinned: List<RecentVisitItem> = emptyList(),
  val recent: List<RecentVisitItem> = emptyList()
)
