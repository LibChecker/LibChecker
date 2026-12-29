package com.absinthe.libchecker.domain.app.sync

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteException
import androidx.room3.Room
import androidx.room3.executeSQL
import androidx.room3.useWriterConnection
import androidx.test.core.os.Parcelables
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.data.app.AndroidAppListItemFactory
import com.absinthe.libchecker.data.app.LocalAppDataSource
import com.absinthe.libchecker.data.app.LocalAppListRepository
import com.absinthe.libchecker.data.app.LocalInstalledAppRepository
import com.absinthe.libchecker.data.app.LocalPackageChangeObserver
import com.absinthe.libchecker.database.LCDatabase
import com.absinthe.libchecker.domain.app.feature.FeatureScanStatus
import com.absinthe.libchecker.domain.app.feature.FeatureUpdate
import com.absinthe.libchecker.domain.app.feature.Features
import com.absinthe.libchecker.domain.app.list.AppListItemFactory
import com.absinthe.libchecker.domain.app.list.usecase.InitializeAppListUseCase
import com.absinthe.libchecker.domain.app.list.usecase.InitializePendingAppFeaturesUseCase
import com.absinthe.libchecker.domain.app.model.PackageChangeState
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.app.repository.PackageListLoadException
import com.absinthe.libchecker.domain.app.sync.SyncAppListChangesUseCase.Request
import com.absinthe.libchecker.domain.app.sync.SyncAppListChangesUseCase.Result
import com.absinthe.libchecker.utils.PackageUtils
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SyncAppListChangesInstrumentedTest {

  @Test
  fun frozenArchiveMetadataAllowsFeatureResultsToReachTheInstalledRow() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val installed = Parcelables.forceParcel(context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_META_DATA), PackageInfo.CREATOR)
    checkNotNull(installed.applicationInfo).enabled = false
    // Exercise the same archive fallback as a disabled package, without disabling the test app.
    val resolved = PackageUtils.resolveFrozenPackageInfo(installed, PackageManager.GET_META_DATA)
    assertEquals("Archive fallback lost the install revision", installed.firstInstallTime, resolved.firstInstallTime)
    assertEquals("Archive fallback lost the update revision", installed.lastUpdateTime, resolved.lastUpdateTime)
    val database = Room.inMemoryDatabaseBuilder(context, LCDatabase::class.java).build()
    try {
      val rows = LocalAppListRepository(database.lcDao())
      rows.upsertItem(AndroidAppListItemFactory(context).create(installed, true).copy(features = -1))
      InitializePendingAppFeaturesUseCase(rows, packages(mapOf(installed.packageName to resolved)))()
      assertNotEquals("Feature results were rejected as belonging to a different installation", -1, rows.getItem(installed.packageName)?.features)
    } finally {
      database.close()
    }
  }

  @Test
  fun featureRefreshPreservesPartialEvidenceAndRejectsStaleWrites() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    val name = info.packageName
    val database = Room.inMemoryDatabaseBuilder(context, LCDatabase::class.java).build()
    try {
      val rows = LocalAppListRepository(database.lcDao())
      val old = AndroidAppListItemFactory(context).create(info, true).copy(features = Features.KOTLIN_USED)
      rows.upsertItem(old)
      val partial = FeatureUpdate(name, old.installedTime, old.lastUpdatedTime, Features.JETPACK_COMPOSE, FeatureScanStatus.RETRY)
      rows.updateFeatures(listOf(partial))
      assertEquals(Features.KOTLIN_USED or Features.JETPACK_COMPOSE, rows.getItem(name)?.features)
      assertEquals(listOf(name), rows.getUninitializedFeaturePackageNames())

      val complete = partial.copy(status = FeatureScanStatus.COMPLETE)
      rows.updateFeatures(listOf(complete.copy(lastUpdatedTime = old.lastUpdatedTime - 1)))
      assertEquals(listOf(name), rows.getUninitializedFeaturePackageNames())
      rows.updateFeatures(listOf(complete))
      rows.updateFeatures(listOf(partial.copy(flags = Features.KOTLIN_USED)))
      assertEquals(complete.storedFlags, rows.getItem(name)?.features)
      assertEquals(emptyList<String>(), rows.getUninitializedFeaturePackageNames())

      rows.upsertItem(old)
      val limited = partial.copy(status = FeatureScanStatus.BUDGET_EXHAUSTED)
      rows.updateFeatures(listOf(limited))
      assertEquals(limited.storedFlags or Features.KOTLIN_USED, rows.getItem(name)?.features)
      assertEquals(emptyList<String>(), rows.getUninitializedFeaturePackageNames())

      rows.upsertItem(old.copy(features = -1))
      rows.updateFeatures(listOf(partial))
      assertEquals(Features.JETPACK_COMPOSE, rows.getItem(name)?.features)
      assertEquals(listOf(name), rows.getUninitializedFeaturePackageNames())
    } finally {
      database.close()
    }
  }

  @Test
  fun pendingRefreshRetriesAnUnavailableArchiveOnTheNextSync() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val info = Parcelables.forceParcel(context.packageManager.getPackageInfo(context.packageName, 0), PackageInfo.CREATOR)
    val name = info.packageName
    val database = Room.inMemoryDatabaseBuilder(context, LCDatabase::class.java).build()
    try {
      val rows = LocalAppListRepository(database.lcDao())
      rows.upsertItem(AndroidAppListItemFactory(context).create(info, true).copy(features = Features.KOTLIN_USED))
      val initialize = InitializePendingAppFeaturesUseCase(rows, packages(mapOf(name to info)))
      val app = checkNotNull(info.applicationInfo)
      val source = app.sourceDir
      app.sourceDir = "/missing.apk"
      initialize()
      assertEquals(Features.KOTLIN_USED, checkNotNull(rows.getItem(name)).features and Features.KOTLIN_USED)
      assertEquals(listOf(name), rows.getUninitializedFeaturePackageNames())

      app.sourceDir = source
      initialize()
      assertEquals(emptyList<String>(), rows.getUninitializedFeaturePackageNames())
      assertEquals(Features.KOTLIN_USED, checkNotNull(rows.getItem(name)).features and Features.KOTLIN_USED)
    } finally {
      database.close()
    }
  }

  @Test
  fun refreshRepairsMissedReinstallAndPackageEventsConverge() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val name = context.packageName
    val info = Parcelables.forceParcel(context.packageManager.getPackageInfo(name, 0), PackageInfo.CREATOR)
    val installed = mutableMapOf(name to info)
    val database = Room.inMemoryDatabaseBuilder(context, LCDatabase::class.java).build()
    try {
      val rows = LocalAppListRepository(database.lcDao())
      val sync = SyncAppListChangesUseCase(packages(installed), rows, AndroidAppListItemFactory(context))
      assertEquals(Result.Changed(), sync(Request.ApplyPackageChanges(listOf(PackageChangeState.Added(name)))))
      assertEquals(info.firstInstallTime, rows.getItem(name)?.installedTime)
      assertEquals(Result.NoChanges, sync(Request.RefreshAll))

      info.firstInstallTime++
      assertEquals(Result.Changed(setOf(name)), sync(Request.RefreshAll))
      assertEquals(info.firstInstallTime, rows.getItem(name)?.installedTime)
      assertEquals(Result.NoChanges, sync(Request.RefreshAll))

      info.versionName = "replacement"
      val changes = listOf(PackageChangeState.Removed(name), PackageChangeState.Replaced(name))
      assertEquals(Result.Changed(setOf(name)), sync(Request.ApplyPackageChanges(changes)))
      assertEquals("replacement", rows.getItem(name)?.versionName)

      // An explicit same-version replacement still signals the row with identical Room fields.
      assertEquals(Result.Changed(setOf(name)), sync(Request.ApplyPackageChanges(listOf(PackageChangeState.Replaced(name)))))
      installed.clear()
      assertEquals(Result.Changed(), sync(Request.ApplyPackageChanges(listOf(PackageChangeState.Removed(name)))))
      assertNull(rows.getItem(name))
      assertEquals(Result.NoChanges, sync(Request.RefreshAll))
    } finally {
      database.close()
    }
  }

  @Test
  fun coldRefreshChecksRoomNamesBeforeDeletingRowsButAcceptsConfirmedVisibilityChanges() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    val host = checkNotNull(info.applicationInfo)
    val other = ApplicationInfo(host).apply { packageName = "other.1" }
    var visible = listOf(host, other)
    val source = LocalAppDataSource(hostPackage = context.packageName, readInstalledApplications = { visible }) { listOf(info) }
    val installed = LocalInstalledAppRepository(source, LocalPackageChangeObserver(context, source))
    val database = Room.inMemoryDatabaseBuilder(context, LCDatabase::class.java).build()
    try {
      val rows = LocalAppListRepository(database.lcDao())
      val factory = AndroidAppListItemFactory(context)
      val original = factory.create(info, true)
      val previous = listOf(original) + (1..40).map { original.copy(packageName = "other.$it") }
      rows.replaceItems(previous)
      val sync = SyncAppListChangesUseCase(installed, rows, factory)
      assertThrows(PackageListLoadException::class.java) {
        runBlocking { sync(Request.RefreshAll) }
      }
      assertEquals(previous.toSet(), rows.getItems().toSet())

      visible = listOf(host)
      assertEquals(Result.Changed(), sync(Request.RefreshAll))
      assertEquals(listOf(original), rows.getItems())
    } finally {
      database.close()
    }
  }

  @Test
  fun cancelledReloadKeepsThePreviousListAndCompletedReloadPublishesAllValidRows() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val database = Room.inMemoryDatabaseBuilder(context, LCDatabase::class.java).build()
    try {
      val rows = LocalAppListRepository(database.lcDao())
      val real = context.packageManager.getPackageInfo(context.packageName, 0)
      val original = AndroidAppListItemFactory(context).create(real, true)
      rows.upsertItem(original)
      val installed = (1..120).map { PackageInfo().apply { packageName = "fixture.app$it" } }.associateBy { it.packageName }
      val initialize = InitializeAppListUseCase(
        packages(installed),
        rows,
        object : AppListItemFactory {
          override fun create(packageInfo: PackageInfo, delayInitFeatures: Boolean) = original.copy(packageName = packageInfo.packageName).also { require(it.packageName != "fixture.app120") }
        }
      )

      val prepared = CountDownLatch(1)
      val resume = CountDownLatch(1)
      val job = launch(Dispatchers.IO) {
        initialize { progress ->
          if (progress == 55) {
            prepared.countDown()
            check(resume.await(10, TimeUnit.SECONDS))
          }
        }
      }
      try {
        assertTrue(prepared.await(10, TimeUnit.SECONDS))
        assertEquals(listOf(original), rows.getItems())
      } finally {
        job.cancel()
        resume.countDown()
        job.join()
      }
      assertEquals(listOf(original), rows.getItems())
      assertTrue(initialize {})
      assertEquals(installed.keys - "fixture.app120", rows.getItems().map { it.packageName }.toSet())
    } finally {
      database.close()
    }
  }

  @Test
  fun aFailedDatabaseWriteRollsBackBothReplacementAndRefreshDelta() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val database = Room.inMemoryDatabaseBuilder(context, LCDatabase::class.java).build()
    try {
      val rows = LocalAppListRepository(database.lcDao())
      val info = context.packageManager.getPackageInfo(context.packageName, 0)
      val base = AndroidAppListItemFactory(context).create(info, true)
      val original = listOf(base.copy(packageName = "old"), base.copy(packageName = "update"))
      database.lcDao().insert(original)
      val added = base.copy(packageName = "new")
      val changed = original.last().copy(versionName = "updated")
      database.useWriterConnection {
        it.executeSQL("CREATE TRIGGER reject_delta BEFORE UPDATE ON item_table BEGIN SELECT RAISE(ABORT, 'test update'); END")
        it.executeSQL("CREATE TRIGGER reject_replacement BEFORE INSERT ON item_table WHEN NEW.packageName = 'bad' BEGIN SELECT RAISE(ABORT, 'test insert'); END")
      }
      assertThrows(SQLiteException::class.java) {
        runBlocking { rows.replaceItems(listOf(added, base.copy(packageName = "bad"))) }
      }
      assertEquals(original.toSet(), rows.getItems().toSet())
      assertThrows(SQLiteException::class.java) {
        runBlocking { rows.applyFullRefresh(listOf(added), listOf("old"), listOf(changed)) }
      }
      assertEquals(original.toSet(), rows.getItems().toSet())
    } finally {
      database.close()
    }
  }

  private fun packages(installed: Map<String, PackageInfo>): InstalledAppRepository {
    val type = InstalledAppRepository::class.java
    return Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
      when (method.name) {
        "getApplicationMap", "refreshApplicationMap" -> installed
        "getApplicationList" -> installed.values.toList()
        "getPackageInfo" -> installed[args[0] as String]
        else -> error(method.name)
      }
    } as InstalledAppRepository
  }
}
