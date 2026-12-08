package com.absinthe.libchecker.domain.app.detail.presentation

import android.content.pm.PackageInfo

internal sealed interface DetailAnalysisTarget {
  val source: String
  data class Installed(override val source: String) : DetailAnalysisTarget
  data class Archive(override val source: String) : DetailAnalysisTarget
  data class Preview(override val source: String) : DetailAnalysisTarget
}

internal sealed interface DetailAnalysisState {
  val target: DetailAnalysisTarget?

  data object Idle : DetailAnalysisState {
    override val target = null
  }

  // Each transition has its own identity, including repeated requests for the same source.
  class Loading(override val target: DetailAnalysisTarget) : DetailAnalysisState
  class Ready(override val target: DetailAnalysisTarget, val info: PackageInfo) : DetailAnalysisState
  class Failed(override val target: DetailAnalysisTarget, val reason: Failure) : DetailAnalysisState

  enum class Failure { ARCHIVED, NOT_FOUND, UNREADABLE, STORAGE, PREVIEW }
}
