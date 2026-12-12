package com.absinthe.libchecker.di

import com.absinthe.libchecker.data.InstallMarkerStore
import com.absinthe.libchecker.data.snapshot.FileSnapshotCaptureStage
import com.absinthe.libchecker.data.snapshot.LocalSnapshotDatabaseBackupExporter
import com.absinthe.libchecker.data.snapshot.LocalSnapshotDatabaseBackupRestorer
import com.absinthe.libchecker.data.snapshot.LocalSnapshotDatabaseFileRepository
import com.absinthe.libchecker.data.snapshot.ProtoSnapshotArchiveCodec
import com.absinthe.libchecker.database.LCDatabase
import com.absinthe.libchecker.database.backup.RoomBackup
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.backup.archive.SnapshotArchiveCodec
import com.absinthe.libchecker.domain.snapshot.backup.archive.SnapshotArchiveUseCase
import com.absinthe.libchecker.domain.snapshot.backup.presentation.SnapshotBackupViewModel
import com.absinthe.libchecker.domain.snapshot.backup.repository.SnapshotDatabaseFileRepository
import com.absinthe.libchecker.domain.snapshot.backup.usecase.BackupSnapshotArchiveToUriUseCase
import com.absinthe.libchecker.domain.snapshot.backup.usecase.BuildSnapshotRestorePlanUseCase
import com.absinthe.libchecker.domain.snapshot.backup.usecase.CreateSnapshotDatabaseBackupUseCase
import com.absinthe.libchecker.domain.snapshot.backup.usecase.GetSnapshotBackupTargetUseCase
import com.absinthe.libchecker.domain.snapshot.backup.usecase.RestoreSnapshotArchiveFromUriUseCase
import com.absinthe.libchecker.domain.snapshot.backup.usecase.RestoreSnapshotDatabaseBackupUseCase
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelection
import com.absinthe.libchecker.domain.snapshot.track.repository.SnapshotTrackChangeRepository
import java.io.File
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val snapshotBackupModule = module {
  single<SnapshotDatabaseFileRepository> { LocalSnapshotDatabaseFileRepository(get()) }
  single<SnapshotArchiveCodec> { ProtoSnapshotArchiveCodec() }

  factory {
    val cacheDir = androidContext().cacheDir
    SnapshotArchiveUseCase(get(), get(), get(), get(), get()) {
      FileSnapshotCaptureStage(File.createTempFile("snapshot-archive-", ".stage", cacheDir))
    }
  }
  single {
    val context = androidContext()
    BuildSnapshotRestorePlanUseCase(context.contentResolver, File(context.cacheDir, "snapshot-restore"))
  }
  factory { GetSnapshotBackupTargetUseCase(get(), get()) }
  factory { BackupSnapshotArchiveToUriUseCase(androidContext().contentResolver, get()) }
  factory { RoomBackup(androidContext(), get<LCDatabase>(), LCDatabase.DATABASE_NAME) }
  factory { CreateSnapshotDatabaseBackupUseCase(LocalSnapshotDatabaseBackupExporter(get())) }
  factory {
    val installMarkers = get<InstallMarkerStore>()
    val selection = get<SnapshotSelection>()
    val snapshots = get<SnapshotRepository>()
    val tracks = get<SnapshotTrackChangeRepository>()
    RestoreSnapshotDatabaseBackupUseCase(
      databaseBackupRestorer = LocalSnapshotDatabaseBackupRestorer(get()),
      baseline = get(),
      invalidateApps = installMarkers::onDatabaseRestored,
      notifyTracks = tracks::markChanged,
      reconcileSelection = { selection.restoreFrom(snapshots) }
    )
  }
  factory { RestoreSnapshotArchiveFromUriUseCase(androidContext().contentResolver, get()) }

  viewModel {
    SnapshotBackupViewModel(
      backupSnapshotArchiveToUriUseCase = get(),
      restoreSnapshotArchiveFromUriUseCase = get(),
      getSnapshotBackupTargetUseCase = get(),
      buildSnapshotRestorePlanUseCase = get(),
      createSnapshotDatabaseBackupUseCase = get(),
      restoreSnapshotDatabaseBackupUseCase = get(),
      formatSnapshotTimestampUseCase = get()
    )
  }
}
