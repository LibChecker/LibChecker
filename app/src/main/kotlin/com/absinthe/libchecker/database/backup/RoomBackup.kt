package com.absinthe.libchecker.database.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.system.Os
import androidx.room3.RoomDatabase
import androidx.room3.useWriterConnection
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDiffCache
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotWrites
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber

/** Database file operations. The caller owns the operation and any document picker. */
class RoomBackup(
  context: Context,
  private val roomDatabase: RoomDatabase,
  private val databaseName: String
) {
  private val context = context.applicationContext

  suspend fun backup(destination: Uri): RoomBackupResult {
    var committed: RoomBackupResult? = null
    return try {
      withContext(Dispatchers.IO) {
        exportMutex.withLock {
          withBackupCopy { input ->
            currentCoroutineContext().ensureActive()
            // A picked document can already exist. After truncation, finish the copy;
            // successful close commits it even if cancellation races the return dispatch.
            requireNotNull(context.contentResolver.openOutputStream(destination, "wt")) {
              "Unable to open backup destination"
            }.use { output -> input.copyTo(output) }
            committed = RoomBackupResult(true, "success", RoomBackupResult.EXIT_CODE_SUCCESS)
          }
          checkNotNull(committed)
        }
      }
    } catch (cancelled: CancellationException) {
      committed ?: throw cancelled
    } catch (failure: Exception) {
      Timber.e(failure, "Database backup failed")
      RoomBackupResult(false, failure.message ?: "Database backup failed", RoomBackupResult.EXIT_CODE_ERROR)
    }
  }

  suspend fun restore(source: File, validate: suspend (File, Int) -> Unit = { _, _ -> }): RoomBackupResult = withContext(Dispatchers.IO) {
    doRestore(source, validate)
  }

  internal suspend fun withBackupCopy(transfer: suspend (InputStream) -> Unit) {
    val copy = File.createTempFile("room-export-", ".sqlite3", context.cacheDir)
    try {
      copy.inputStream().use { input ->
        copy.outputStream().use { output ->
          // Unlink early so process death also releases the private copy.
          if (!copy.delete()) throw IOException("Cannot unlink staged database export")
          SnapshotWrites.exclusive {
            SnapshotDiffCache.exclusive {
              checkpointDatabase {
                databaseFile().inputStream().use { it.copyTo(output) }
              }
            }
          }
        }
        transfer(input)
      }
    } finally {
      if (copy.exists() && !copy.delete()) Timber.w("Could not remove staged database export")
    }
  }

  private suspend fun doRestore(source: File, validate: suspend (File, Int) -> Unit): RoomBackupResult {
    var closed = false
    return runCatching {
      if (source.exists().not()) {
        return RoomBackupResult(
          success = false,
          message = "Backup file does not exist",
          exitCode = RoomBackupResult.EXIT_CODE_ERROR_BACKUP_FILE_CHOOSER
        )
      }
      if (source.extension.equals("aes", ignoreCase = true)) {
        return RoomBackupResult(
          success = false,
          message = "Encrypted RoomBackup files are no longer supported",
          exitCode = RoomBackupResult.EXIT_CODE_ERROR_RESTORE_BACKUP_IS_ENCRYPTED
        )
      }
      if (source.hasSqliteHeader().not()) {
        return RoomBackupResult(
          success = false,
          message = "Backup file is not a plain SQLite database",
          exitCode = RoomBackupResult.EXIT_CODE_ERROR_RESTORE_BACKUP_IS_ENCRYPTED
        )
      }

      val target = databaseFile()
      val directory = requireNotNull(target.parentFile)
      directory.mkdirs()
      val staged = File.createTempFile("restore-", ".sqlite3", directory)
      try {
        staged.outputStream().use { output ->
          source.inputStream().use { it.copyTo(output) }
          output.fd.sync()
        }
        val version = SQLiteDatabase.openDatabase(staged.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
          if (!db.isDatabaseIntegrityOk) throw IOException("Corrupt SQLite backup")
          db.version
        }
        validate(staged, version)
        removeClosedSidecars(staged)
        checkpointDatabase()
        closed = true
        roomDatabase.close()
        removeClosedSidecars(target)
        Os.rename(staged.path, target.path)
      } finally {
        context.deleteDatabase(staged.name)
      }

      Timber.d("Database restored from $source")
      RoomBackupResult(
        success = true,
        message = "success",
        exitCode = RoomBackupResult.EXIT_CODE_SUCCESS
      )
    }.getOrElse { e ->
      if (e !is Exception || (e is CancellationException && !closed)) throw e
      Timber.e(e, "Database restore failed")
      RoomBackupResult(
        success = false,
        message = e.message ?: "Database restore failed",
        exitCode = if (closed) RoomBackupResult.EXIT_CODE_REOPEN_ORIGINAL_DATABASE else RoomBackupResult.EXIT_CODE_ERROR
      )
    }
  }

  private suspend fun checkpointDatabase(afterCheckpoint: () -> Unit = {}) {
    roomDatabase.useWriterConnection { connection ->
      connection.usePrepared("PRAGMA wal_checkpoint(TRUNCATE)") { statement ->
        if (statement.step()) {
          val busy = statement.getLong(0)
          if (busy != 0L) {
            throw IOException("Database checkpoint is busy")
          }
        }
      }
      // Keep the writer connection until the private copy is complete.
      afterCheckpoint()
    }
  }

  private fun databaseFile(): File {
    return context.getDatabasePath(databaseName)
  }

  private fun removeClosedSidecars(database: File) {
    val wal = File(database.path + "-wal")
    val journal = File(database.path + "-journal")
    if (wal.length() > 0 || journal.length() > 0) {
      throw IOException("Database still has pending journal data")
    }
    for (file in listOf(wal, journal, File(database.path + "-shm"))) {
      if (file.exists() && !file.delete()) throw IOException("Cannot remove database sidecar: $file")
    }
  }

  private fun File.hasSqliteHeader(): Boolean {
    val expectedHeader = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
    if (length() < expectedHeader.size) {
      return false
    }
    val actualHeader = ByteArray(expectedHeader.size)
    inputStream().use { input ->
      return input.read(actualHeader) == expectedHeader.size &&
        actualHeader.contentEquals(expectedHeader)
    }
  }

  private companion object {
    // Concurrent exports can share a destination.
    val exportMutex = Mutex()
  }
}
