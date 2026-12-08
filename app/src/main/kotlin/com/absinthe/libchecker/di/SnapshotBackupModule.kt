package com.absinthe.libchecker.di

import com.absinthe.libchecker.LibCheckerApp
import com.absinthe.libchecker.data.InstallMarkerStore
import com.absinthe.libchecker.data.InstallMarkerStore.Marker
import com.absinthe.libchecker.data.snapshot.FileSnapshotCaptureStage
import com.absinthe.libchecker.data.snapshot.LocalSnapshotDatabaseBackupExporter
import com.absinthe.libchecker.data.snapshot.LocalSnapshotDatabaseBackupRestorer
import com.absinthe.libchecker.data.snapshot.LocalSnapshotDatabaseFileRepository
import com.absinthe.libchecker.data.snapshot.ProtoSnapshotArchiveCodec
import com.absinthe.libchecker.database.LCDatabase
import com.absinthe.libchecker.database.backup.RoomBackup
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
import com.jakewharton.processphoenix.ProcessPhoenix
import java.io.File
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.core.parameter.parametersOf
import org.koin.dsl.module

val snapshotBackupModule = module {
  single<SnapshotDatabaseFileRepository> { LocalSnapshotDatabaseFileRepository() }
  single<SnapshotArchiveCodec> { ProtoSnapshotArchiveCodec() }

  factory {
    val cacheDir = androidContext().cacheDir
    SnapshotArchiveUseCase(get(), get(), get(), get(), get()) {
      FileSnapshotCaptureStage(File.createTempFile("snapshot-archive-", ".stage", cacheDir))
    }
  }
  factory { BuildSnapshotRestorePlanUseCase(androidContext().contentResolver) }
  factory { GetSnapshotBackupTargetUseCase(get(), get()) }
  factory { BackupSnapshotArchiveToUriUseCase(androidContext().contentResolver, get()) }
  factory { (roomBackup: RoomBackup) ->
    CreateSnapshotDatabaseBackupUseCase(
      databaseBackupExporter = LocalSnapshotDatabaseBackupExporter(
        roomBackup = roomBackup,
        databaseName = LCDatabase.DATABASE_NAME,
        database = { LCDatabase.getDatabase() }
      )
    )
  }
  factory { (roomBackup: RoomBackup) ->
    val installMarkers = get<InstallMarkerStore>()
    RestoreSnapshotDatabaseBackupUseCase(
      contentResolver = androidContext().contentResolver,
      databaseBackupRestorer = LocalSnapshotDatabaseBackupRestorer(
        roomBackup = roomBackup,
        databaseName = LCDatabase.DATABASE_NAME,
        database = { LCDatabase.getDatabase() }
      ),
      baseline = get(),
      onDatabaseClosed = { restored ->
        if (restored) installMarkers.clear(Marker.APP_LIST_INITIALIZED, commit = true)
        ProcessPhoenix.triggerRebirth(LibCheckerApp.app)
      }
    )
  }
  factory { RestoreSnapshotArchiveFromUriUseCase(androidContext().contentResolver, get()) }

  viewModel {
    SnapshotBackupViewModel(
      backupSnapshotArchiveToUriUseCase = get(),
      restoreSnapshotArchiveFromUriUseCase = get(),
      getSnapshotBackupTargetUseCase = get(),
      buildSnapshotRestorePlanUseCase = get(),
      createSnapshotDatabaseBackupUseCaseFactory = { roomBackup ->
        get {
          parametersOf(roomBackup)
        }
      },
      restoreSnapshotDatabaseBackupUseCaseFactory = { roomBackup ->
        get {
          parametersOf(roomBackup)
        }
      },
      formatSnapshotTimestampUseCase = get()
    )
  }
}
