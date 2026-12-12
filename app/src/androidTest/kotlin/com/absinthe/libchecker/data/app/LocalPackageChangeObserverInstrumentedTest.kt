package com.absinthe.libchecker.data.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.net.Uri
import android.os.Looper
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.domain.app.model.PackageChangeState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

@SdkSuppress(minSdkVersion = 33)
class LocalPackageChangeObserverInstrumentedTest {
  private lateinit var receiver: BroadcastReceiver
  private val context = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
    override fun registerReceiver(target: BroadcastReceiver?, filter: IntentFilter, flags: Int): Intent? {
      receiver = checkNotNull(target)
      return null
    }

    override fun registerReceiver(
      target: BroadcastReceiver?,
      filter: IntentFilter,
      permission: String?,
      scheduler: android.os.Handler?,
      flags: Int
    ): Intent? = registerReceiver(target, filter, flags)

    override fun unregisterReceiver(receiver: BroadcastReceiver) = Unit
  }

  @Test
  fun packageStateBurstsAreTargetedAndNeverMasqueradeAsUpgrades() = runBlocking {
    var enumerations = 0
    var lookups = 0
    val source = LocalAppDataSource(readPackage = { name, _ ->
      assertNotSame(Looper.getMainLooper(), Looper.myLooper())
      lookups++
      installed(name).apply { applicationInfo!!.enabled = false }
    }) {
      enumerations++
      listOf(installed("target").apply { applicationInfo!!.enabled = true })
    }
    source.getApplicationList()
    val observer = LocalPackageChangeObserver(context, source)
    val scope = CoroutineScope(Dispatchers.Main.immediate)
    val installedEvents = mutableListOf<List<PackageChangeState>>()
    val uri = Uri.parse("package:target")
    suspend fun send(component: String, replace: Boolean = false) {
      withContext(Dispatchers.Main) {
        if (replace) receiver.onReceive(context, Intent(Intent.ACTION_PACKAGE_REPLACED, uri))
        val intent = Intent(Intent.ACTION_PACKAGE_CHANGED, uri)
          .putExtra(Intent.EXTRA_CHANGED_COMPONENT_NAME_LIST, arrayOf(component))
        repeat(20) { receiver.onReceive(context, intent) }
      }
      withTimeout(5000) { scope.coroutineContext[Job]!!.children.forEach { it.join() } }
    }
    val subscription = observer.packageChanges.onEach { installedEvents.add(it) }.launchIn(this)
    try {
      withContext(Dispatchers.Main) { observer.start(scope) }
      send("target.SomeActivity")
      assertEquals(0, lookups)
      send("target")
      assertEquals(1, lookups)
      assertEquals(false, source.getApplicationMap().getValue("target").applicationInfo!!.enabled)
      assertEquals(setOf("target"), source.displayChanges.value.packages)
      send("target")
      assertEquals(2, lookups)
      assertEquals(1L, source.displayChanges.value.revision)
      assertEquals(1L, source.applicationRevision.value)
      assertTrue(installedEvents.isEmpty())
      send("target", replace = true)
      assertEquals(3, lookups)
      assertEquals(1L, source.displayChanges.value.revision)
      assertEquals(listOf(listOf(PackageChangeState.Replaced("target"))), installedEvents)
      assertEquals(1, enumerations)
    } finally {
      withContext(Dispatchers.Main) { observer.stop() }
      scope.cancel()
      subscription.cancel()
    }
  }

  @Test
  fun stoppingDuringLookupCancelsRetries() = runBlocking {
    lateinit var observer: LocalPackageChangeObserver
    var reads = 0
    val source = LocalAppDataSource(readPackage = { _, _ ->
      reads++
      runBlocking(Dispatchers.Main) { observer.stop() }
      error("Unavailable")
    }) { emptyList() }
    source.getApplicationList(false)
    observer = LocalPackageChangeObserver(context, source)
    val scope = CoroutineScope(Dispatchers.Main.immediate)
    try {
      withContext(Dispatchers.Main) {
        observer.start(scope)
        receiver.onReceive(context, Intent(Intent.ACTION_PACKAGE_ADDED, Uri.parse("package:missing")))
      }
      withTimeout(5000) { scope.coroutineContext[Job]!!.children.forEach { it.join() } }
      assertEquals(1, reads)
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun retriesOnlyMissingPackagesAndBoundsPersistentFailures() = runBlocking {
    val reads = mutableMapOf<String, Int>()
    val source = LocalAppDataSource(readPackage = { name, _ ->
      val attempt = reads.getOrDefault(name, 0) + 1
      reads[name] = attempt
      if (name == "removed") {
        runBlocking(Dispatchers.Main) {
          receiver.onReceive(context, Intent(Intent.ACTION_PACKAGE_REMOVED, Uri.parse("package:$name")))
        }
        error("Removed during lookup")
      }
      if (name == "missing" || (name == "late" && attempt == 1)) error("Unavailable")
      installed(name)
    }) { emptyList() }
    source.getApplicationList(false)
    val observer = LocalPackageChangeObserver(context, source)
    val scope = CoroutineScope(Dispatchers.Main.immediate)
    val result = async(start = CoroutineStart.UNDISPATCHED) { observer.packageChanges.take(2).toList() }
    try {
      withContext(Dispatchers.Main) {
        observer.start(scope)
        for (name in listOf("ready", "late", "missing", "removed")) {
          receiver.onReceive(context, Intent(Intent.ACTION_PACKAGE_ADDED, Uri.parse("package:$name")))
        }
      }
      assertEquals(
        listOf(
          listOf(PackageChangeState.Added("ready")),
          listOf(PackageChangeState.Removed("removed"), PackageChangeState.Added("late"))
        ),
        withTimeout(5000) { result.await() }
      )
      withTimeout(5000) { scope.coroutineContext[Job]!!.children.forEach { it.join() } }
      assertEquals(mapOf("ready" to 1, "late" to 2, "missing" to 3, "removed" to 1), reads)
    } finally {
      withContext(Dispatchers.Main) { observer.stop() }
      scope.cancel()
      result.cancel()
    }
  }

  @Test
  fun burstPublishesOnceAfterBackgroundCacheUpdate() = runBlocking {
    var reads = 0
    val source = LocalAppDataSource(readPackage = { name, _ ->
      assertNotSame(Looper.getMainLooper(), Looper.myLooper())
      reads++
      installed(name)
    }) { emptyList() }
    source.getApplicationList(false)
    val observer = LocalPackageChangeObserver(context, source)
    val scope = CoroutineScope(Dispatchers.Main.immediate)
    val result = async(start = CoroutineStart.UNDISPATCHED) { observer.packageChanges.first() }
    try {
      withContext(Dispatchers.Main) {
        observer.start(scope)
        repeat(20) { index ->
          val uri = Uri.parse("package:app.$index")
          receiver.onReceive(context, Intent(Intent.ACTION_PACKAGE_ADDED, uri))
          receiver.onReceive(context, Intent(Intent.ACTION_PACKAGE_REPLACED, uri))
        }
      }
      assertEquals(List(20) { PackageChangeState.Replaced("app.$it") }, withTimeout(5000) { result.await() })
      assertEquals(20, reads)
      assertEquals(20, source.getApplicationCount(false))
    } finally {
      withContext(Dispatchers.Main) { observer.stop() }
      scope.cancel()
      result.cancel()
    }
  }

  private fun installed(name: String) = PackageInfo().apply {
    packageName = name
    applicationInfo = ApplicationInfo().apply {
      flags = ApplicationInfo.FLAG_INSTALLED
      sourceDir = "/$name.apk"
    }
  }
}
