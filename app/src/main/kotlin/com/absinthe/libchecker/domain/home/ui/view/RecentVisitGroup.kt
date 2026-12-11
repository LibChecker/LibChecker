package com.absinthe.libchecker.domain.home.ui.view

import com.absinthe.libchecker.ui.home.RecentVisitItem

data class RecentVisitGroup(
  val pinned: List<RecentVisitItem> = emptyList(),
  val recent: List<RecentVisitItem> = emptyList()
)
