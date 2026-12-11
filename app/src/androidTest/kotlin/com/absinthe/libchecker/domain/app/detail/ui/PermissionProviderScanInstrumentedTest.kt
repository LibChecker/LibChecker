package com.absinthe.libchecker.domain.app.detail.ui

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.os.Looper
import android.view.KeyEvent
import android.view.ViewGroup
import androidx.core.view.descendants
import androidx.fragment.app.Fragment
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.platform.view.inspector.WindowInspectorCompat
import com.absinthe.libchecker.domain.app.detail.action.DetailItemResolver
import com.absinthe.libchecker.domain.app.detail.action.ProviderPermissionItem
import com.absinthe.libchecker.domain.app.detail.ui.base.showPermissionProviders
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.snapshot.track.ui.TrackActivity
import com.absinthe.libchecker.domain.statistics.reference.ui.LibReferenceActivity
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class PermissionProviderScanInstrumentedTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val permission = "test.permission.READ"

  @Test
  fun scanFromMainReadsInventoryAndProvidersOffMainAndReturnsFirstMatches() = runBlocking {
    val resolver = resolver { }
    withContext(Dispatchers.Main) {
      assertEquals(
        listOf(ProviderPermissionItem("read", "first"), ProviderPermissionItem("write", "second")),
        resolver.getPermissionProviders(permission)
      )
      assertTrue(resolver.getPermissionProviders("unmatched.permission").isEmpty())
    }
  }

  @Test
  fun backCancelsInFlightLookupBeforeItCanReadAnotherPackageOrPublishPartialMatches() {
    val calls = AtomicInteger()
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val resolver = resolver {
      if (calls.incrementAndGet() == 2) {
        entered.countDown()
        check(release.await(20, TimeUnit.SECONDS))
      }
    }
    ActivityScenario.launch(TrackActivity::class.java).use { scenario ->
      lateinit var scan: Job
      val navigation = instrumentation.addMonitor(LibReferenceActivity::class.java.name, null, true)
      try {
        scenario.onActivity { activity ->
          val fragment = Fragment(android.R.layout.simple_list_item_1)
          activity.supportFragmentManager.beginTransaction().add(android.R.id.content, fragment).commitNow()
          scan = fragment.showPermissionProviders(permission, resolver)
        }
        assertTrue("second lookup never started", entered.await(5, TimeUnit.SECONDS))
        await {
          WindowInspectorCompat.getGlobalWindowViews().filterIsInstance<ViewGroup>().any { root ->
            root.hasWindowFocus() && root.descendants.any { it is LinearProgressIndicator && it.isShown && it.isIndeterminate }
          }
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        await { scan.isCancelled }
        release.countDown()
        runBlocking { withTimeout(5_000) { scan.join() } }
        assertEquals(2, calls.get())
        assertEquals(0, navigation.hits)
      } finally {
        release.countDown()
        instrumentation.removeMonitor(navigation)
      }
    }
  }

  private fun await(condition: () -> Boolean) = runBlocking {
    withTimeout(5_000) {
      while (!withContext(Dispatchers.Main) { condition() }) delay(16)
    }
  }

  private fun resolver(beforeLookup: () -> Unit): DetailItemResolver {
    val koin = GlobalContext.get()
    val apps = listOf(
      packageWithProviders("read", provider("first", read = permission), provider("duplicate", write = permission)),
      packageWithProviders("write", provider("second", write = permission)),
      packageWithProviders("none", provider("ignored", read = "another.permission"))
    )
    val repository = object : InstalledAppRepository by koin.get<InstalledAppRepository>() {
      override fun getApplicationList(forceUpdate: Boolean): List<PackageInfo> {
        assertNotSame(Looper.getMainLooper(), Looper.myLooper())
        return apps
      }

      override fun getPackageInfo(packageName: String, flags: Int, resolveFrozenArchiveInfo: Boolean): PackageInfo {
        assertNotSame(Looper.getMainLooper(), Looper.myLooper())
        assertEquals(PackageManager.GET_PROVIDERS, flags)
        beforeLookup()
        return apps.first { it.packageName == packageName }
      }
    }
    return DetailItemResolver(instrumentation.targetContext.packageManager, repository, koin.get(), koin.get())
  }

  private fun packageWithProviders(pkg: String, vararg providers: ProviderInfo) = PackageInfo().apply {
    packageName = pkg
    this.providers = arrayOf(*providers)
  }

  private fun provider(name: String, read: String? = null, write: String? = null) = ProviderInfo().apply {
    this.name = name
    readPermission = read
    writePermission = write
  }
}
