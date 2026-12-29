package com.absinthe.libchecker.domain.app.detail.insight

sealed interface LibraryInsightUiState {
  data object Hidden : LibraryInsightUiState
  data object Loading : LibraryInsightUiState
  data object Unavailable : LibraryInsightUiState
  data class Content(val content: LibraryInsightContent) : LibraryInsightUiState
}
