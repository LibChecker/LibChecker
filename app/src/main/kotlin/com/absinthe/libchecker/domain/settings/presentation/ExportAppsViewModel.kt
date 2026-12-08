package com.absinthe.libchecker.domain.settings.presentation

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.absinthe.libchecker.domain.app.list.export.ExportInstalledAppsToUriUseCase
import com.absinthe.libchecker.domain.app.list.export.NoAppsToExport
import com.absinthe.libchecker.domain.app.list.export.ResidualDocument
import com.absinthe.libchecker.domain.settings.model.ExportAppsDialogState as State
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber

class ExportAppsViewModel(private val export: ExportInstalledAppsToUriUseCase) : ViewModel() {
  private val mutableState = MutableStateFlow<State>(State.Ready)
  val state = mutableState.asStateFlow()
  private var job: Job? = null

  fun choosing() {
    mutableState.value = State.Preparing
  }

  fun destination(uri: Uri?) {
    if (job?.isCompleted == false) return
    if (uri == null) {
      mutableState.value = State.Ready
      return
    }
    mutableState.value = State.Exporting(0)
    job = viewModelScope.launch {
      try {
        val result = export.exportCreatedDocument(uri) { percent ->
          mutableState.update { if (it is State.Exporting) State.Exporting(percent) else it }
        }
        mutableState.value = State.Done(result.appCount, result.partialCount)
      } catch (failure: Exception) {
        val residual = failure.suppressed.any { it is ResidualDocument }
        val cancelled = failure is CancellationException
        mutableState.value = if (cancelled && !residual) {
          State.Ready
        } else {
          Timber.w(failure, "Application export failed")
          State.Failed(if (cancelled) null else failure.localizedMessage ?: failure.toString(), failure is NoAppsToExport, residual)
        }
        if (cancelled) throw failure
      }
    }
  }

  fun cancel() {
    if (state.value is State.Exporting) {
      mutableState.value = State.Cancelling
      job?.cancel()
    }
  }
}
