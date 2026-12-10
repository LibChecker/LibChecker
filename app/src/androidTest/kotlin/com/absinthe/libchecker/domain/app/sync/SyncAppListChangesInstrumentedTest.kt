package com.absinthe.libchecker.domain.app.sync

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.room3.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.data.app.AndroidAppListItemFactory
import com.absinthe.libchecker.data.app.LocalAppListRepository
import com.absinthe.libchecker.database.LCDatabase
import com.absinthe.libchecker.database.entity.FeatureScanStatus
import com.absinthe.libchecker.database.entity.FeatureUpdate
import com.absinthe.libchecker.database.entity.Features
import com.absinthe.libchecker.domain.app.list.usecase.InitializePendingAppFeaturesUseCase
import com.absinthe.libchecker.domain.app.model.PackageChangeState
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.app.sync.SyncAppListChangesUseCase.Request
import com.absinthe.libchecker.domain.app.sync.SyncAppListChangesUseCase.Result
import com.absinthe.libchecker.utils.PackageUtils
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SyncAppListChangesInstrumentedTest {

  @Test
  fun frozenArchiveMetadataAllowsFeatureResultsToReachTheInstalledRow() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val installed = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_META_DATA)
    installed.applicationInfo = ApplicationInfo(checkNotNull(installed.applicationInfo)).apply { enabled = false }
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
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    val name = info.packageName
    val database = Room.inMemoryDatabaseBuilder(context, LCDatabase::class.java).build()
    try {
      val rows = LocalAppListRepository(database.lcDao())
      rows.upsertItem(AndroidAppListItemFactory(context).create(info, true).copy(features = Features.KOTLIN_USED))
      val initialize = InitializePendingAppFeaturesUseCase(rows, packages(mapOf(name to info)))
      val app = ApplicationInfo(checkNotNull(info.applicationInfo))
      info.applicationInfo = app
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
    val info = context.packageManager.getPackageInfo(name, 0)
    val installed = mutableMapOf(name to info)
    val database = Room.inMemoryDatabaseBuilder(context, LCDatabase::class.java).build()
    try {
      val rows = LocalAppListRepository(database.lcDao())
      val sync = SyncAppListChangesUseCase(packages(installed), rows, AndroidAppListItemFactory(context))
      assertEquals(Result.Changed, sync(Request.ApplyPackageChanges(listOf(PackageChangeState.Added(name)))))
      assertEquals(info.firstInstallTime, rows.getItem(name)?.installedTime)
      assertEquals(Result.NoChanges, sync(Request.RefreshAll))

      info.firstInstallTime++
      assertEquals(Result.Changed, sync(Request.RefreshAll))
      assertEquals(info.firstInstallTime, rows.getItem(name)?.installedTime)
      assertEquals(Result.NoChanges, sync(Request.RefreshAll))

      info.versionName = "replacement"
      val changes = listOf(PackageChangeState.Removed(name), PackageChangeState.Replaced(name))
      assertEquals(Result.Changed, sync(Request.ApplyPackageChanges(changes)))
      assertEquals("replacement", rows.getItem(name)?.versionName)

      installed.clear()
      assertEquals(Result.Changed, sync(Request.ApplyPackageChanges(listOf(PackageChangeState.Removed(name)))))
      assertNull(rows.getItem(name))
      assertEquals(Result.NoChanges, sync(Request.RefreshAll))
    } finally {
      database.close()
    }
  }

  private fun packages(installed: Map<String, PackageInfo>): InstalledAppRepository {
    val type = InstalledAppRepository::class.java
    return Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
      when (method.name) {
        "getApplicationMap" -> installed
        "getPackageInfo" -> installed[args[0] as String]
        else -> error(method.name)
      }
    } as InstalledAppRepository
  }
}
