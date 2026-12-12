package com.absinthe.libchecker.domain.snapshot.backup.presentation

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.absinthe.libchecker.domain.snapshot.backup.archive.SnapshotArchiveUseCase
import com.absinthe.libchecker.domain.snapshot.backup.model.SnapshotBackupTarget
import com.absinthe.libchecker.domain.snapshot.backup.repository.SnapshotDatabaseBackupExportResult
import com.absinthe.libchecker.domain.snapshot.backup.usecase.BackupSnapshotArchiveToUriUseCase
import com.absinthe.libchecker.domain.snapshot.backup.usecase.BuildSnapshotRestorePlanUseCase
import com.absinthe.libchecker.domain.snapshot.backup.usecase.CreateSnapshotDatabaseBackupUseCase
import com.absinthe.libchecker.domain.snapshot.backup.usecase.GetSnapshotBackupTargetUseCase
import com.absinthe.libchecker.domain.snapshot.backup.usecase.RestoreSnapshotArchiveFromUriUseCase
import com.absinthe.libchecker.domain.snapshot.backup.usecase.RestoreSnapshotDatabaseBackupUseCase
import com.absinthe.libchecker.domain.snapshot.backup.usecase.SnapshotArchiveBackupResult
import com.absinthe.libchecker.domain.snapshot.backup.usecase.SnapshotRestorePlan
import com.absinthe.libchecker.domain.snapshot.display.FormatSnapshotTimestampUseCase
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

class SnapshotBackupViewModel(
  private val backupSnapshotArchiveToUriUseCase: BackupSnapshotArchiveToUriUseCase,
  private val restoreSnapshotArchiveFromUriUseCase: RestoreSnapshotArchiveFromUriUseCase,
  private val getSnapshotBackupTargetUseCase: GetSnapshotBackupTargetUseCase,
  private val buildSnapshotRestorePlanUseCase: BuildSnapshotRestorePlanUseCase,
  private val createSnapshotDatabaseBackupUseCase: CreateSnapshotDatabaseBackupUseCase,
  private val restoreSnapshotDatabaseBackupUseCase: RestoreSnapshotDatabaseBackupUseCase,
  private val formatSnapshotTimestampUseCase: FormatSnapshotTimestampUseCase
) : ViewModel() {

  private val state = MutableStateFlow(UiState())
  internal val uiState = state.asStateFlow()

  internal fun onLocalBackupRequested() {
    if (!state.value.idle) return
    state.update { it.copy(backup = BackupState.Checking) }
    viewModelScope.launch {
      val next = runCatching {
        when (val target = withContext(Dispatchers.IO) { getSnapshotBackupTargetUseCase() }) {
          is SnapshotBackupTarget.Archive -> BackupState.CreateArchive(target.fileName)
          SnapshotBackupTarget.Database -> BackupState.Choosing
          SnapshotBackupTarget.Empty -> BackupState.Completed(BackupResult.Archive(SnapshotArchiveBackupResult.Empty))
        }
      }.getOrElseRecoverable {
        Timber.e(it)
        BackupState.Completed(BackupResult.Failed)
      }
      state.update { it.copy(backup = next) }
    }
  }

  // Reserve the operation before launching SAF. Neither rotation nor another tap
  // should launch a second picker or allow a queued restore to take its place.
  internal fun beginBackupPicker(expected: BackupState): Boolean {
    if (expected != BackupState.Choosing && expected !is BackupState.CreateArchive) return false
    val current = state.value
    return current.backup === expected && state.compareAndSet(current, current.copy(backup = BackupState.Picking))
  }

  internal fun cancelBackupRequest(expected: BackupState) {
    if (expected != BackupState.Choosing && expected != BackupState.Picking) return
    state.update { if (it.backup === expected) it.copy(backup = BackupState.Idle) else it }
  }

  fun shouldRestoreFromLaunchUri(uri: Uri): Boolean {
    return buildSnapshotRestorePlanUseCase.shouldRestoreFromLaunchUri(uri)
  }

  internal fun consumeBackupResult(result: BackupState.Completed) {
    state.update { if (it.backup === result) it.copy(backup = BackupState.Idle) else it }
  }

  internal fun consumeRestoreResult(result: RestoreState.Completed) {
    state.update { if (it.restore === result) it.copy(restore = RestoreState.Idle) else it }
  }

  fun createDatabaseBackup(destination: Uri) = launchBackup {
    BackupResult.Database(createSnapshotDatabaseBackupUseCase(destination))
  }

  fun backup(uri: Uri) = launchBackup {
    BackupResult.Archive(backupSnapshotArchiveToUriUseCase(uri))
  }

  private fun launchBackup(export: suspend () -> BackupResult) {
    val current = state.value
    if (!current.idle && current.backup != BackupState.Picking) return
    state.update { it.copy(backup = BackupState.Running) }
    viewModelScope.launch {
      val result = runCatching {
        export()
      }.getOrElseRecoverable { failure ->
        Timber.e(failure)
        BackupResult.Failed
      }
      state.update { it.copy(backup = BackupState.Completed(result)) }
    }
  }

  internal class RestoreConfirmation(val plan: SnapshotRestorePlan) {
    private val decision = CompletableDeferred<Boolean>()

    fun respond(approved: Boolean) {
      decision.complete(approved)
    }

    suspend fun await(): Boolean = decision.await()
  }

  private suspend fun confirmRestore(plan: SnapshotRestorePlan): Boolean {
    val request = RestoreConfirmation(plan)
    state.update { it.copy(confirmation = request) }
    return try {
      request.await()
    } finally {
      state.update { it.copy(confirmation = null) }
    }
  }

  fun restoreBackup(
    uri: Uri,
    fromPicker: Boolean
  ) {
    val current = state.value
    if (current.restore is RestoreState.Running || current.backup != BackupState.Idle) return
    if ((current.restore as? RestoreState.Completed)?.uri == uri) return

    state.update { it.copy(restore = RestoreState.Running(uri)) }
    viewModelScope.launch {
      val result = runCatching {
        buildSnapshotRestorePlanUseCase.withStagedBackup(uri) { plan, staged ->
          if ((!fromPicker || plan == SnapshotRestorePlan.DatabaseBackup) && !confirmRestore(plan)) {
            return@withStagedBackup RestoreBackupResult.Cancelled
          }
          when (plan) {
            SnapshotRestorePlan.DatabaseBackup -> {
              val restored = restoreSnapshotDatabaseBackupUseCase(staged)
              RestoreBackupResult.DatabaseBackup(restored.success)
            }

            SnapshotRestorePlan.ArchiveBackup -> RestoreBackupResult.ArchiveBackup(restoreArchive(Uri.fromFile(staged.file)))
          }
        }
      }.getOrElseRecoverable { failure ->
        Timber.e(failure)
        RestoreBackupResult.Failed
      }

      state.update { it.copy(restore = RestoreState.Completed(uri, result)) }
    }
  }

  private suspend fun restoreArchive(uri: Uri): ArchiveRestoreSummary? {
    val result = runCatching {
      restoreSnapshotArchiveFromUriUseCase(uri)
    }.onFailure {
      Timber.e("restore with new format failed: $it")
    }.getOrNull() ?: return null

    return result.toArchiveRestoreSummary()
  }

  private fun SnapshotArchiveUseCase.RestoreResult.toArchiveRestoreSummary(): ArchiveRestoreSummary {
    return ArchiveRestoreSummary(
      items = timeStampCounts.map { (timestamp, count) ->
        ArchiveRestoreSummaryItem(
          formattedTimestamp = formatSnapshotTimestampUseCase(timestamp),
          count = count
        )
      }
    )
  }

  sealed interface RestoreBackupResult {
    data object Cancelled : RestoreBackupResult
    data object Failed : RestoreBackupResult
    data class DatabaseBackup(val success: Boolean) : RestoreBackupResult

    data class ArchiveBackup(
      val summary: ArchiveRestoreSummary?
    ) : RestoreBackupResult
  }

  data class ArchiveRestoreSummary(
    val items: List<ArchiveRestoreSummaryItem>
  )

  data class ArchiveRestoreSummaryItem(
    val formattedTimestamp: String,
    val count: Int
  )

  internal data class UiState(
    val backup: BackupState = BackupState.Idle,
    val restore: RestoreState = RestoreState.Idle,
    val confirmation: RestoreConfirmation? = null
  ) {
    val idle: Boolean
      get() = backup == BackupState.Idle && restore == RestoreState.Idle

    val loading: Boolean
      get() = confirmation == null && (backup == BackupState.Running || restore is RestoreState.Running)
  }

  internal sealed interface BackupState {
    data object Idle : BackupState
    data object Checking : BackupState
    data class CreateArchive(val fileName: String) : BackupState
    data object Choosing : BackupState
    data object Picking : BackupState
    data object Running : BackupState
    data class Completed(val result: BackupResult) : BackupState
  }

  internal sealed interface BackupResult {
    data class Database(val result: SnapshotDatabaseBackupExportResult) : BackupResult
    data class Archive(val result: SnapshotArchiveBackupResult) : BackupResult
    data object Failed : BackupResult
  }

  internal sealed interface RestoreState {
    data object Idle : RestoreState
    data class Running(val uri: Uri) : RestoreState
    data class Completed(val uri: Uri, val result: RestoreBackupResult) : RestoreState
  }
}
