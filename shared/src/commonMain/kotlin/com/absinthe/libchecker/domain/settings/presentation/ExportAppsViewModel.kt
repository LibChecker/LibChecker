package com.absinthe.libchecker.domain.settings.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.absinthe.libchecker.diagnostics.SharedDiagnostics
import com.absinthe.libchecker.domain.app.list.export.InstalledAppsExport
import com.absinthe.libchecker.domain.app.list.export.NoAppsToExport
import com.absinthe.libchecker.domain.settings.model.ExportAppsDialogState as State
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ExportAppsViewModel(
  private val export: InstalledAppsExport,
  private val errorMessage: (Exception) -> String? = { it.message }
) : ViewModel() {
  private val mutableState = MutableStateFlow<State>(State.Ready)
  val state = mutableState.asStateFlow()
  private var job: Job? = null

  fun choosing() {
    mutableState.value = State.Preparing
  }

  fun destination(uri: String?) {
    if (job?.isCompleted == false) return
    if (uri == null) {
      mutableState.value = State.Ready
      return
    }
    mutableState.value = State.Exporting(0)
    job = viewModelScope.launch {
      runCatching {
        val result = export.exportDocument(uri, beforeCommit = {
          withContext(Dispatchers.Main.immediate) {
            mutableState.update { if (it is State.Exporting) it.copy(canCancel = false) else it }
          }
        }) { percent ->
          mutableState.update { if (it is State.Exporting) it.copy(progress = percent) else it }
        }
        mutableState.value = State.Done(result.appCount, result.partialCount)
      }.getOrElse { failure ->
        when (failure) {
          is CancellationException -> {
            mutableState.value = State.Incomplete(null, empty = false)
            throw failure
          }

          is Exception -> {
            SharedDiagnostics.sink?.warn(failure, "Application export failed")
            mutableState.value = State.Incomplete(errorMessage(failure) ?: failure.toString(), failure is NoAppsToExport)
          }

          else -> throw failure
        }
      }
    }
  }

  fun cancel() {
    if ((state.value as? State.Exporting)?.canCancel == true) {
      mutableState.value = State.Cancelling
      job?.cancel()
    }
  }
}
