package com.absinthe.libchecker.database

import androidx.room3.testing.MigrationTestHelper
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.data.snapshot.ProtoSnapshotArchiveCodec
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotItemsUseCase
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class HistoricalMigrationInstrumentedTest(private val version: Int) {
  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "schema {0}")
    fun versions(): List<Int> {
      val assets = InstrumentationRegistry.getInstrumentation().context.assets
      val versions = requireNotNull(assets.list(LCDatabase::class.java.name))
        .filter { it.endsWith(".json") }
        .map { it.removeSuffix(".json").toInt() }
        .sorted()
      check(versions.isNotEmpty() && versions == (12..versions.last()).toList())
      return versions
    }
  }

  @Test
  fun preservesHistoryAcrossUpgradeAndReopen() = runBlocking {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    val name = "migration-$version-${UUID.randomUUID()}"
    val helper = MigrationTestHelper(
      instrumentation,
      context.getDatabasePath(name),
      AndroidSQLiteDriver(),
      LCDatabase::class
    )
    try {
      helper.createDatabase(version).use { seed(it) }
      repeat(2) {
        val database = LCDatabase.openDatabase(name)
        try {
          val dao = database.lcDao()
          assertNull(dao.pendingPublication())
          assertEquals("Example", dao.getItem("example.app")?.label)
          assertEquals("example.app", dao.getTrackItems().single().packageName)
          assertEquals(2, dao.getTimeStamps().size)
          assertEquals(2, dao.getSnapshots().size)
          for (time in listOf(12L, 123L)) {
            assertEquals(time, dao.getTimeStamp(time)?.timestamp)
            val snapshot = requireNotNull(dao.getSnapshot(time, "example.app"))
            assertEquals(time, snapshot.versionCode)
            assertEquals("[\"permission.$time\"]", snapshot.permissions)
            assertEquals("[]", snapshot.resourceInfo)
            assertFalse(snapshot.hasResourceStats())
            assertEquals(if (version >= 19) 4096L else 0L, snapshot.packageSize)
            val codec = ProtoSnapshotArchiveCodec()
            val bytes = ByteArrayOutputStream()
            codec.write(snapshot, bytes)
            assertEquals(snapshot.copy(id = null), codec.read(bytes.toByteArray().inputStream()))
          }
          val diff = requireNotNull(
            CompareSnapshotItemsUseCase()(
              dao.getSnapshot(12, "example.app"),
              dao.getSnapshot(123, "example.app"),
              dao.getTrackItems().map { it.packageName }.toSet()
            )
          )
          assertEquals(12L, diff.versionCodeDiff.old)
          assertEquals(123L, diff.versionCodeDiff.new)
        } finally {
          database.close()
        }
      }
    } finally {
      context.deleteDatabase(name)
    }
  }

  private fun seed(connection: SQLiteConnection) {
    val flags = if (version < 20) "isSplitApk, isKotlinUsed" else "features"
    val values = if (version < 20) "0, 1" else "1"
    val variant = if (version >= 16) ", variant" else ""
    val variantValue = if (version >= 16) ", 0" else ""
    connection.execSQL(
      "INSERT INTO item_table (packageName, label, versionName, versionCode, installedTime, " +
        "lastUpdatedTime, isSystem, abi, targetApi, $flags$variant) " +
        "VALUES ('example.app', 'Example', '1', 1, 1, 2, 0, 0, 33, $values$variantValue)"
    )
    connection.execSQL("INSERT INTO track_table (packageName) VALUES ('example.app')")
    val extra = buildMap {
      if (version >= 17) put("metadata", "'[]'")
      if (version >= 19) put("packageSize", "4096")
      if (version >= 21) {
        put("compileSdk", "33")
        put("minSdk", "26")
      }
    }
    val columns = extra.keys.joinToString("") { ", $it" }
    val literals = extra.values.joinToString("") { ", $it" }
    for (time in listOf(12L, 123L)) {
      connection.execSQL("INSERT INTO timestamp_table (timestamp) VALUES ($time)")
      connection.execSQL(
        "INSERT INTO snapshot_table (packageName, timeStamp, label, versionName, versionCode, " +
          "installedTime, lastUpdatedTime, isSystem, abi, targetApi, nativeLibs, services, " +
          "activities, receivers, providers, permissions$columns) " +
          "VALUES ('example.app', $time, 'Example', '1', $time, 1, 2, 0, 0, 33, " +
          "'[]', '[]', '[]', '[]', '[]', '[\"permission.$time\"]'$literals)"
      )
    }
  }
}
