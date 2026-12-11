package com.absinthe.libchecker.database.backup

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.room3.PooledConnection
import androidx.room3.RoomDatabase
import androidx.room3.executeSQL
import androidx.room3.immediateTransaction
import androidx.room3.useWriterConnection
import androidx.sqlite.SQLiteStatement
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

  suspend fun restore(source: File, validate: suspend (File, Int) -> Unit): RoomBackupResult = withContext(Dispatchers.IO) {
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
          db.rawQuery(
            "SELECT name FROM sqlite_master WHERE type NOT IN ('table', 'index') " +
              "OR (type = 'table' AND upper(sql) NOT LIKE 'CREATE TABLE %') LIMIT 1",
            null
          ).use { require(!it.moveToFirst()) { "Unsupported backup schema object" } }
          if (!db.isDatabaseIntegrityOk) throw IOException("Corrupt SQLite backup")
          db.version
        }
        validate(staged, version)
        removeClosedSidecars(staged)
        SQLiteDatabase.openDatabase(staged.path, null, SQLiteDatabase.OPEN_READONLY).use { sourceDb ->
          replaceRows(sourceDb)
        }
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
      if (e !is Exception || e is CancellationException) throw e
      Timber.e(e, "Database restore failed")
      RoomBackupResult(
        success = false,
        message = e.message ?: "Database restore failed",
        exitCode = RoomBackupResult.EXIT_CODE_ERROR
      )
    }
  }

  // Android's framework driver pools native connections. ATTACH and DETACH can land
  // on different connections. Keep the backup isolated and write through Room so
  // existing collectors see the committed changes via its own invalidation triggers.
  private suspend fun replaceRows(source: SQLiteDatabase) {
    roomDatabase.useWriterConnection { writer ->
      writer.immediateTransaction {
        executeSQL("DELETE FROM diff_table")
        executeSQL("DELETE FROM snapshot_publication")
        for (table in listOf("item_table", "snapshot_table", "timestamp_table", "track_table")) {
          executeSQL("DELETE FROM $table")
          copyTable(source, table)
          val expected = source.compileStatement("SELECT count(*) FROM $table").use { it.simpleQueryForLong() }
          usePrepared("SELECT count(*) FROM $table") { count ->
            check(count.step() && count.getLong(0) == expected) { "Incomplete restore of $table" }
          }
        }
        restoreSnapshotSequence(source)
      }
    }
  }

  private suspend fun PooledConnection.copyTable(source: SQLiteDatabase, table: String) {
    // Migrations can leave columns in a different physical order. Use only names
    // from the live schema and never execute SQL supplied by the backup.
    val columns = usePrepared("PRAGMA table_info($table)") { schema ->
      buildList {
        while (schema.step()) {
          add(Column(schema.getText(1), schema.getText(2).equals("TEXT", ignoreCase = true)))
        }
      }
    }
    val names = columns.joinToString { it.name }
    val parameters = columns.joinToString { "?" }
    val projection = columns.joinToString { column ->
      // Keep each projected row below the API 26 CursorWindow limit. Oversized
      // text is fetched as a scalar, which bypasses CursorWindow entirely.
      val name = column.name
      if (column.text) "CASE WHEN length(CAST($name AS BLOB)) > 32768 THEN 0 ELSE $name END" else name
    }
    usePrepared("INSERT INTO $table ($names) VALUES ($parameters)") { insert ->
      var lastId: Long? = null
      while (true) {
        currentCoroutineContext().ensureActive()
        val after = if (lastId == null) "" else "WHERE rowid > ?"
        val arguments = lastId?.let { arrayOf(it.toString()) }
        // Bound cursor refills on large tables and admit negative legacy row ids.
        val query = "SELECT rowid, $projection FROM $table $after ORDER BY rowid LIMIT 64"
        source.rawQuery(query, arguments).use { rows ->
          if (!rows.moveToFirst()) return@usePrepared
          do {
            val id = rows.getLong(0)
            // A generated column can shadow rowid while remaining invisible to table_info.
            val previous = lastId
            require(rows.getType(0) == Cursor.FIELD_TYPE_INTEGER && (previous == null || id > previous)) {
              "Invalid pagination key in $table"
            }
            columns.forEachIndexed { index, column ->
              insert.bindColumn(index + 1, rows, column, source, table, id)
            }
            insert.step()
            insert.reset()
            lastId = id
          } while (rows.moveToNext())
        }
      }
    }
  }

  private data class Column(val name: String, val text: Boolean)

  private fun SQLiteStatement.bindColumn(
    index: Int,
    rows: Cursor,
    column: Column,
    source: SQLiteDatabase,
    table: String,
    id: Long
  ) {
    when (rows.getType(index)) {
      Cursor.FIELD_TYPE_NULL -> bindNull(index)

      Cursor.FIELD_TYPE_STRING -> {
        require(column.text) { "Expected integer in $table.${column.name}" }
        bindText(index, rows.getString(index))
      }

      Cursor.FIELD_TYPE_INTEGER -> {
        if (column.text) {
          val query = "SELECT ${column.name} FROM $table WHERE rowid = ? AND typeof(${column.name}) = 'text'"
          source.compileStatement(query).use {
            it.bindLong(1, id)
            bindText(index, requireNotNull(it.simpleQueryForString()))
          }
        } else {
          bindLong(index, rows.getLong(index))
        }
      }

      else -> error("Unsupported backup value in $table.${column.name}")
    }
  }

  private suspend fun PooledConnection.restoreSnapshotSequence(source: SQLiteDatabase) {
    // Older migrated schemas may use INTEGER PRIMARY KEY without AUTOINCREMENT.
    val hasSequence = "SELECT 1 FROM sqlite_master WHERE name = 'sqlite_sequence'"
    if (!usePrepared(hasSequence) { it.step() }) return
    val saved = if (source.rawQuery(hasSequence, null).use { it.moveToFirst() }) {
      source.compileStatement("SELECT coalesce(max(seq), 0) FROM sqlite_sequence WHERE name = 'snapshot_table'")
        .use { it.simpleQueryForLong() }
    } else {
      0L
    }
    executeSQL("DELETE FROM sqlite_sequence WHERE name = 'snapshot_table'")
    usePrepared(
      "INSERT INTO sqlite_sequence(name, seq) SELECT 'snapshot_table', max(?, coalesce(max(id), 0)) FROM snapshot_table"
    ) {
      it.bindLong(1, saved)
      it.step()
    }
  }

  private suspend fun checkpointDatabase(afterCheckpoint: () -> Unit) {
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
