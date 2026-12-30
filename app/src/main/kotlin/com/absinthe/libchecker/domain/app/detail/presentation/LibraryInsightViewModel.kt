package com.absinthe.libchecker.domain.app.detail.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.absinthe.libchecker.domain.app.detail.insight.LibraryInsightCatalog
import com.absinthe.libchecker.domain.app.detail.insight.LibraryInsightRepository
import com.absinthe.libchecker.domain.app.detail.insight.LibraryInsightResult
import com.absinthe.libchecker.domain.app.detail.insight.LibraryInsightUiState
import com.absinthe.libchecker.domain.app.detail.insight.RemoteDocumentResult
import com.absinthe.libchecker.domain.app.detail.insight.ResolveLibraryInsightUseCase
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class LibraryInsightViewModel(
  private val resolveLibraryInsight: ResolveLibraryInsightUseCase,
  private val repository: LibraryInsightRepository
) : ViewModel() {

  private val _state = MutableStateFlow<LibraryInsightUiState>(LibraryInsightUiState.Hidden)
  val state: StateFlow<LibraryInsightUiState> = _state.asStateFlow()
  private var job: Job? = null
  private var preloadJob: Deferred<LibraryInsightCatalog?>? = null

  fun preload() {
    if (preloadJob == null) {
      preloadJob = viewModelScope.async {
        runCatching { (repository.getCatalog() as? RemoteDocumentResult.Success)?.value }
          .getOrElseRecoverable { null }
      }
    }
  }

  internal fun load(key: String, detail: DetailSessionAccess, localeTag: String, nativeLibrary: Boolean) {
    val info = detail.packageInfoStateFlow.value ?: return
    job?.cancel()
    _state.value = LibraryInsightUiState.Hidden
    job = viewModelScope.launch {
      detail.packageInfoStateFlow.collectLatest { current ->
        if (current !== info) {
          _state.value = LibraryInsightUiState.Hidden
          return@collectLatest
        }
        val context = currentCoroutineContext()
        var supported = false
        val result = runCatching {
          val prefetched = preloadJob?.await()
          preloadJob = null
          detail.readPackage(current) {
            val installed = detail.isInstalledTarget
            if (nativeLibrary) {
              resolveLibraryInsight.resolveNativeLibrary(key, current, localeTag, installed, prefetched)
            } else {
              resolveLibraryInsight(key, current, localeTag, installed, prefetched) {
                context.ensureActive()
                supported = true
                _state.value = LibraryInsightUiState.Loading
              }
            }
          }
        }.getOrElseRecoverable {
          if (supported) LibraryInsightResult.Unavailable else LibraryInsightResult.NotSupported
        }
        context.ensureActive()
        _state.value = when (result) {
          is LibraryInsightResult.Content -> LibraryInsightUiState.Content(result.content)
          LibraryInsightResult.NotSupported -> LibraryInsightUiState.Hidden
          LibraryInsightResult.Unavailable -> LibraryInsightUiState.Unavailable
        }
      }
    }
  }
}
