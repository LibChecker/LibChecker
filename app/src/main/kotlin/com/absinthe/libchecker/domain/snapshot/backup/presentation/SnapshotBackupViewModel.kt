package com.absinthe.libchecker.domain.snapshot.backup.presentation

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.absinthe.libchecker.database.backup.RoomBackup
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
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

class SnapshotBackupViewModel(
  private val backupSnapshotArchiveToUriUseCase: BackupSnapshotArchiveToUriUseCase,
  private val restoreSnapshotArchiveFromUriUseCase: RestoreSnapshotArchiveFromUriUseCase,
  private val getSnapshotBackupTargetUseCase: GetSnapshotBackupTargetUseCase,
  private val buildSnapshotRestorePlanUseCase: BuildSnapshotRestorePlanUseCase,
  private val createSnapshotDatabaseBackupUseCaseFactory: (RoomBackup) -> CreateSnapshotDatabaseBackupUseCase,
  private val restoreSnapshotDatabaseBackupUseCaseFactory: (RoomBackup) -> RestoreSnapshotDatabaseBackupUseCase,
  private val formatSnapshotTimestampUseCase: FormatSnapshotTimestampUseCase
) : ViewModel() {

  private var activeRestoreUri: Uri? = null
  private var restoreJob: Job? = null
  private var restoreResultAction: ((RestoreBackupResult) -> Unit)? = null
  private var completedRestore: CompletedRestore? = null

  suspend fun onLocalBackupRequested(isExternalStorageWritable: Boolean): LocalBackupAction = withContext(Dispatchers.IO) {
    if (!isExternalStorageWritable) {
      return@withContext LocalBackupAction.StorageUnavailable
    }

    when (val target = getSnapshotBackupTargetUseCase()) {
      is SnapshotBackupTarget.Archive -> LocalBackupAction.CreateArchive(target.fileName)
      SnapshotBackupTarget.Database -> LocalBackupAction.CreateDatabase
      SnapshotBackupTarget.Empty -> LocalBackupAction.NoSnapshot
    }
  }

  fun shouldRestoreFromLaunchUri(uri: Uri): Boolean {
    return buildSnapshotRestorePlanUseCase.shouldRestoreFromLaunchUri(uri)
  }

  fun getActiveRestoreUri(): Uri? {
    return activeRestoreUri.takeIf { restoreJob?.isActive == true }
  }

  fun invalidateCompletedRestoreResult() {
    completedRestore = null
  }

  fun createDatabaseBackup(
    roomBackup: RoomBackup,
    onComplete: (SnapshotDatabaseBackupExportResult) -> Unit
  ): Result<Unit> {
    return runCatching {
      createSnapshotDatabaseBackupUseCaseFactory(roomBackup)(onComplete)
    }.onFailure {
      Timber.e(it)
    }
  }

  internal class RestoreConfirmation(val plan: SnapshotRestorePlan) {
    private val decision = CompletableDeferred<Boolean>()

    fun respond(approved: Boolean) {
      decision.complete(approved)
    }

    suspend fun await(): Boolean = decision.await()
  }

  private val pendingConfirmation = MutableStateFlow<RestoreConfirmation?>(null)
  internal val restoreConfirmation = pendingConfirmation.asStateFlow()

  private suspend fun confirmRestore(plan: SnapshotRestorePlan): Boolean {
    val request = RestoreConfirmation(plan)
    pendingConfirmation.value = request
    return try {
      request.await()
    } finally {
      pendingConfirmation.value = null
    }
  }

  fun restoreBackup(
    roomBackup: RoomBackup,
    uri: Uri,
    cacheDir: File,
    fromPicker: Boolean,
    resultAction: (RestoreBackupResult) -> Unit
  ) {
    completedRestore?.takeIf { it.uri == uri }?.let {
      resultAction(it.result)
      return
    }
    if (restoreJob?.isActive == true) {
      if (activeRestoreUri == uri) {
        restoreResultAction = resultAction
      }
      return
    }

    activeRestoreUri = uri
    restoreResultAction = resultAction
    completedRestore = null
    restoreJob = viewModelScope.launch(Dispatchers.IO) {
      val result = try {
        buildSnapshotRestorePlanUseCase.withStagedBackup(uri, cacheDir) { plan, file ->
          if ((!fromPicker || plan == SnapshotRestorePlan.DatabaseBackup) && !confirmRestore(plan)) {
            return@withStagedBackup RestoreBackupResult.Cancelled
          }
          when (plan) {
            SnapshotRestorePlan.DatabaseBackup -> {
              val restored = restoreSnapshotDatabaseBackupUseCaseFactory(roomBackup).restoreStaged(file)
              RestoreBackupResult.DatabaseBackup(restored.success)
            }

            SnapshotRestorePlan.ArchiveBackup -> RestoreBackupResult.ArchiveBackup(restoreArchive(Uri.fromFile(file)))
          }
        }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (failure: Exception) {
        Timber.e(failure)
        RestoreBackupResult.Failed
      }

      withContext(Dispatchers.Main) {
        activeRestoreUri = null
        restoreJob = null
        completedRestore = CompletedRestore(uri, result)
        restoreResultAction?.invoke(result)
        restoreResultAction = null
      }
    }
  }

  fun backup(uri: Uri, resultAction: (SnapshotArchiveBackupResult) -> Unit) = viewModelScope.launch(Dispatchers.IO) {
    val result = runCatching {
      backupSnapshotArchiveToUriUseCase(uri)
    }.onFailure {
      Timber.e(it)
    }.getOrDefault(SnapshotArchiveBackupResult.Failed)
    withContext(Dispatchers.Main) {
      resultAction(result)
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

  private data class CompletedRestore(
    val uri: Uri,
    val result: RestoreBackupResult
  )

  sealed interface LocalBackupAction {
    data class CreateArchive(val fileName: String) : LocalBackupAction
    data object CreateDatabase : LocalBackupAction
    data object StorageUnavailable : LocalBackupAction
    data object NoSnapshot : LocalBackupAction
  }
}
