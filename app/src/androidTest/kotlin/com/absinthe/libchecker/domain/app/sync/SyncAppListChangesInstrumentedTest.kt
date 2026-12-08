package com.absinthe.libchecker.domain.app.sync

import android.content.pm.PackageInfo
import androidx.room3.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.data.app.AndroidAppListItemFactory
import com.absinthe.libchecker.data.app.LocalAppListRepository
import com.absinthe.libchecker.database.LCDatabase
import com.absinthe.libchecker.domain.app.model.PackageChangeState
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.app.sync.SyncAppListChangesUseCase.Request
import com.absinthe.libchecker.domain.app.sync.SyncAppListChangesUseCase.Result
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SyncAppListChangesInstrumentedTest {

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
    return Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ ->
      check(method.name == "getApplicationMap")
      installed
    } as InstalledAppRepository
  }
}
