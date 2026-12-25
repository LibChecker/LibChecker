package com.absinthe.libchecker.database

import androidx.room3.AutoMigration
import androidx.room3.Database
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.room3.migration.Migration
import androidx.sqlite.execSQL
import com.absinthe.libchecker.LibCheckerApp
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.database.entity.SnapshotDiffStoringItem
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.database.entity.SnapshotPublication
import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.database.entity.TrackItem
import kotlinx.coroutines.Dispatchers

@Database(
  entities = [
    LCItem::class,
    SnapshotItem::class, TimeStampItem::class, SnapshotPublication::class,
    TrackItem::class, SnapshotDiffStoringItem::class
  ],
  version = 27,
  exportSchema = true,
  autoMigrations = [
    AutoMigration(from = 21, to = 22),
    AutoMigration(from = 23, to = 24),
    AutoMigration(from = 25, to = 26),
    AutoMigration(from = 26, to = 27)
  ]
)
abstract class LCDatabase : RoomDatabase() {

  abstract fun lcDao(): LCDao

  companion object {
    const val DATABASE_NAME = "lc_database"

    private val INSTANCE: LCDatabase by lazy { openDatabase(DATABASE_NAME) }

    internal fun openDatabase(name: String): LCDatabase = Room.databaseBuilder(
      LibCheckerApp.app,
      LCDatabase::class.java,
      name
    )
      .setQueryCoroutineContext(Dispatchers.IO)
      .addMigrations(*MANUAL_MIGRATIONS)
      .build()

    fun getDatabase(): LCDatabase = INSTANCE

    private fun sqlMigration(from: Int, vararg statements: String) = Migration(from, from + 1) { connection ->
      for (sql in statements) connection.execSQL(sql)
    }

    internal val MIGRATION_24_25 = Migration(24, 25) { connection ->
      val columns = connection.prepare("PRAGMA table_info(`snapshot_table`)").use { statement ->
        buildSet {
          while (statement.step()) add(statement.getText(1))
        }
      }
      // Early v24 builds shipped before these snapshot statistics fields were added.
      mapOf(
        "resourceInfo" to "TEXT NOT NULL DEFAULT '[]'",
        "dexStatsAvailable" to "INTEGER NOT NULL DEFAULT 0",
        "resourceStatsAvailable" to "INTEGER NOT NULL DEFAULT 0"
      ).forEach { (name, definition) ->
        if (name !in columns) {
          connection.execSQL("ALTER TABLE snapshot_table ADD COLUMN `$name` $definition")
        }
      }
      connection.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_snapshot_table_timeStamp_packageName` " +
          "ON `snapshot_table` (`timeStamp`, `packageName`)"
      )
    }

    private val MANUAL_MIGRATIONS = arrayOf(
      sqlMigration(
        1,
        "DROP TABLE IF EXISTS native_lib_table",
        "CREATE TABLE snapshot_table (packageName TEXT NOT NULL, label TEXT NOT NULL, versionName TEXT NOT NULL, " +
          "versionCode INTEGER NOT NULL, installedTime INTEGER NOT NULL, lastUpdatedTime INTEGER NOT NULL, " +
          "isSystem INTEGER NOT NULL, abi INTEGER NOT NULL, targetApi INTEGER NOT NULL, nativeLibs TEXT NOT NULL, " +
          "services TEXT NOT NULL, activities TEXT NOT NULL, receivers TEXT NOT NULL, providers TEXT NOT NULL, " +
          "PRIMARY KEY(packageName))"
      ),
      sqlMigration(
        2,
        "ALTER TABLE item_table ADD COLUMN isSplitApk INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE item_table ADD COLUMN isKotlinUsed INTEGER NOT NULL DEFAULT 0"
      ),
      sqlMigration(
        3,
        "ALTER TABLE snapshot_table ADD COLUMN timeStamp INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE snapshot_table ADD COLUMN permissions TEXT NOT NULL DEFAULT '[]'"
      ),
      sqlMigration(4, "CREATE TABLE timestamp_table (timestamp INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(timestamp))"),
      sqlMigration(5), // TimeStampItem registration only.
      sqlMigration(
        6,
        "CREATE TABLE snapshot_new (id INTEGER, packageName TEXT NOT NULL, timeStamp INTEGER NOT NULL DEFAULT 0, " +
          "label TEXT NOT NULL, versionName TEXT NOT NULL, versionCode INTEGER NOT NULL, installedTime INTEGER NOT NULL, " +
          "lastUpdatedTime INTEGER NOT NULL, isSystem INTEGER NOT NULL, abi INTEGER NOT NULL, targetApi INTEGER NOT NULL, " +
          "nativeLibs TEXT NOT NULL, services TEXT NOT NULL, activities TEXT NOT NULL, receivers TEXT NOT NULL, " +
          "providers TEXT NOT NULL, permissions TEXT NOT NULL, PRIMARY KEY(id))",
        "INSERT INTO snapshot_new (packageName, timeStamp, label, versionName, versionCode, installedTime, " +
          "lastUpdatedTime, isSystem, abi, targetApi, nativeLibs, services, activities, receivers, providers, " +
          "permissions) SELECT packageName, timeStamp, label, versionName, versionCode, installedTime, lastUpdatedTime, " +
          "isSystem, abi, targetApi, nativeLibs, services, activities, receivers, providers, permissions FROM snapshot_table",
        "DROP TABLE snapshot_table",
        "ALTER TABLE snapshot_new RENAME TO snapshot_table"
      ),
      sqlMigration(7, "CREATE TABLE track_table (packageName TEXT NOT NULL, PRIMARY KEY(packageName))"),
      sqlMigration(
        8,
        "CREATE TABLE rules_table (name TEXT NOT NULL, label TEXT NOT NULL, type INTEGER NOT NULL, " +
          "iconIndex INTEGER NOT NULL, isRegexRule INTEGER NOT NULL, PRIMARY KEY(name))"
      ),
      sqlMigration(9, "ALTER TABLE rules_table ADD COLUMN regexName TEXT"),
      sqlMigration(10, "ALTER TABLE item_table ADD COLUMN targetApi INTEGER NOT NULL DEFAULT 0"),
      sqlMigration(
        11,
        "CREATE TABLE diff_table (packageName TEXT NOT NULL, lastUpdatedTime INTEGER NOT NULL, " +
          "diffContent TEXT NOT NULL, PRIMARY KEY(packageName))"
      ),
      sqlMigration(
        12,
        "CREATE TABLE rules_new (_id INTEGER NOT NULL DEFAULT 0, name TEXT NOT NULL, label TEXT NOT NULL, " +
          "type INTEGER NOT NULL DEFAULT 0, iconIndex INTEGER NOT NULL DEFAULT 0, isRegexRule INTEGER NOT NULL DEFAULT 0, " +
          "regexName TEXT, PRIMARY KEY(_id))",
        "DROP TABLE rules_table",
        "ALTER TABLE rules_new RENAME TO rules_table"
      ),
      // Only databases upgraded from v12 have this table in v13.
      sqlMigration(13, "DROP TABLE IF EXISTS rules_table"),
      sqlMigration(14, "ALTER TABLE timestamp_table ADD COLUMN topApps TEXT"),
      sqlMigration(15, "ALTER TABLE item_table ADD COLUMN variant INTEGER NOT NULL DEFAULT 0"),
      sqlMigration(16, "ALTER TABLE snapshot_table ADD COLUMN metadata TEXT NOT NULL DEFAULT '[]'"),
      sqlMigration(
        17,
        "CREATE TABLE item_table_new (packageName TEXT NOT NULL, label TEXT NOT NULL, versionName TEXT NOT NULL, " +
          "versionCode INTEGER NOT NULL, installedTime INTEGER NOT NULL, lastUpdatedTime INTEGER NOT NULL, " +
          "isSystem INTEGER NOT NULL, abi INTEGER NOT NULL, isSplitApk INTEGER NOT NULL, isKotlinUsed INTEGER, " +
          "targetApi INTEGER NOT NULL, variant INTEGER NOT NULL, PRIMARY KEY(packageName))",
        "INSERT INTO item_table_new (packageName, label, versionName, versionCode, installedTime, lastUpdatedTime, " +
          "isSystem, abi, isSplitApk, isKotlinUsed, targetApi, variant) SELECT packageName, label, versionName, " +
          "versionCode, installedTime, lastUpdatedTime, isSystem, abi, isSplitApk, isKotlinUsed, targetApi, " +
          "variant FROM item_table",
        "DROP TABLE item_table",
        "ALTER TABLE item_table_new RENAME TO item_table"
      ),
      sqlMigration(
        18,
        "ALTER TABLE snapshot_table ADD COLUMN packageSize INTEGER NOT NULL DEFAULT 0",
        "DELETE FROM diff_table"
      ),
      sqlMigration(
        19,
        "CREATE TABLE item_table_new (packageName TEXT NOT NULL, label TEXT NOT NULL, versionName TEXT NOT NULL, " +
          "versionCode INTEGER NOT NULL, installedTime INTEGER NOT NULL, lastUpdatedTime INTEGER NOT NULL, " +
          "isSystem INTEGER NOT NULL, abi INTEGER NOT NULL, features INTEGER NOT NULL, targetApi INTEGER NOT NULL, " +
          "variant INTEGER NOT NULL, PRIMARY KEY(packageName))",
        "INSERT INTO item_table_new (packageName, label, versionName, versionCode, installedTime, lastUpdatedTime, " +
          "isSystem, abi, features, targetApi, variant) SELECT packageName, label, versionName, versionCode, " +
          "installedTime, lastUpdatedTime, isSystem, abi, -1, targetApi, variant FROM item_table",
        "DROP TABLE item_table",
        "ALTER TABLE item_table_new RENAME TO item_table"
      ),
      sqlMigration(
        20,
        "ALTER TABLE snapshot_table ADD COLUMN compileSdk INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE snapshot_table ADD COLUMN minSdk INTEGER NOT NULL DEFAULT 0"
      ),
      sqlMigration(
        22,
        "ALTER TABLE snapshot_table ADD COLUMN isArchived INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE diff_table ADD COLUMN isArchived INTEGER NOT NULL DEFAULT 0"
      ),
      MIGRATION_24_25
    )
  }
}
