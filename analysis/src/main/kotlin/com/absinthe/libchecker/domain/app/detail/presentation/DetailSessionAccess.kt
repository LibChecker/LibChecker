package com.absinthe.libchecker.domain.app.detail.presentation

import com.absinthe.libchecker.domain.app.detail.insight.LibraryInsightCatalog
import com.absinthe.libchecker.domain.app.detail.insight.LibraryInsightResult
import kotlinx.coroutines.flow.StateFlow

interface DetailSessionAccess {
  val insightTarget: StateFlow<LibraryInsightTarget?>
}

// Each publication binds the probe to the owning session, even when package names repeat.
fun interface LibraryInsightTarget {
  suspend fun resolve(
    key: String,
    localeTag: String,
    nativeLibrary: Boolean,
    catalog: LibraryInsightCatalog?,
    onSupported: () -> Unit
  ): LibraryInsightResult
}
