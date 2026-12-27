package com.absinthe.libchecker.data.app

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.constant.options.LibReferenceOptions
import com.absinthe.libchecker.database.RulesRepository
import com.absinthe.libchecker.domain.app.model.PackageChangeState
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.app.repository.PackageListLoadException
import com.absinthe.libchecker.domain.statistics.reference.usecase.ComputeLibReferenceUseCase
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalAppDataSourceInstrumentedTest {
  @Test
  fun fullRefreshPublishesFreshFieldsAndRescansOnlyConfirmedChanges() = runBlocking {
    val names = List(100) { "app.$it" }
    var packages = names.map(::installed)
    val source = LocalAppDataSource(readPackage = { name, _ -> packages.single { it.packageName == name } }) { packages }
    val observer = LocalPackageChangeObserver(InstrumentationRegistry.getInstrumentation().targetContext, source)
    val local = LocalInstalledAppRepository(source, observer)
    val reads = mutableListOf<String>()
    var batches = 0
    var permission = "old"
    val repository = object : InstalledAppRepository by local {
      override fun getInstalledPackages(flags: Int): List<PackageInfo> {
        batches++
        return names.map { permissionInfo(it, permission) }
      }

      override fun getPackageInfo(packageName: String, flags: Int, resolveFrozenArchiveInfo: Boolean): PackageInfo {
        reads += packageName
        return permissionInfo(packageName, permission)
      }
    }
    val compute = ComputeLibReferenceUseCase(repository, RulesRepository)
    val config = ComputeLibReferenceUseCase.ReferenceConfig(true, LibReferenceOptions.PERMISSIONS)
    var index = checkNotNull(compute.buildIndex(config) {})
    val first = packages.first()
    val token = source.installationIdentity(first)
    packages = names.map(::installed).also { it.first().versionName = "fresh" }
    val refreshed = source.getApplicationMap(true)
    assertSame(packages.first(), refreshed.getValue("app.0"))
    assertNotSame(first, refreshed.getValue("app.0"))
    assertSame(token, source.installationIdentity(packages.first()))
    assertEquals(0L, source.applicationRevision.value)

    // The package lookup returns the very same instance, even for a replacement.
    for (value in listOf("replacement", "second")) {
      permission = value
      source.updateApplications(listOf(PackageChangeState.Replaced("app.1")))
      reads.clear()
      index = compute.refreshIndex(index, config, source.applicationRevision.value) {}
      assertEquals(listOf("app.1"), reads)
      assertEquals(1, batches)
      val entries = index.snapshotReferences().associate { it.name to it.packageNames }
      assertEquals(mapOf("old" to names.toSet() - "app.1", value to setOf("app.1")), entries)
    }
  }

  private fun permissionInfo(name: String, permission: String) = installed(name).apply {
    requestedPermissions = arrayOf(permission)
  }

  @Test
  fun abiChangeAtTheSameVersionRotatesOnlyTheAffectedIdentity() {
    val field = ApplicationInfo::class.java.getDeclaredField("primaryCpuAbi").apply { isAccessible = true }
    var abi: String? = android.os.Build.SUPPORTED_ABIS.first()
    val source = LocalAppDataSource {
      listOf(installed("target").apply { field.set(applicationInfo, abi) }, installed("other"))
    }
    fun token(name: String) = source.installationIdentity(source.getApplicationMap().getValue(name))
    val first = token("target")
    val other = token("other")
    source.getApplicationMap(true)
    assertSame(first, token("target"))
    abi = null
    source.getApplicationMap(true)
    assertNotSame(first, token("target"))
    assertSame(other, token("other"))
    assertEquals(1L, source.applicationRevision.value)
  }

  @Test
  fun frozenSystemFallbackAndPreviewMatchAnIndependentRebuild() = runBlocking {
    val names = listOf("AaAaAa", "AaAaBB", "AaBBAa", "AaBBBB", "BBAaAa").map { "same.sdk.$it" }
    var packages = names.drop(1).map(::installed)
    val source = LocalAppDataSource { packages }
    val observer = LocalPackageChangeObserver(InstrumentationRegistry.getInstrumentation().targetContext, source)
    val local = LocalInstalledAppRepository(source, observer)
    val repository = object : InstalledAppRepository by local {
      override fun getInstalledPackages(flags: Int) = packages.map { permissionInfo(it.packageName, "CAMERA") }

      override fun getPackageInfo(packageName: String, flags: Int, resolveFrozenArchiveInfo: Boolean): PackageInfo? {
        if (resolveFrozenArchiveInfo) return null
        return permissionInfo(packageName, "CAMERA")
      }
    }
    val compute = ComputeLibReferenceUseCase(repository, RulesRepository)
    val config = ComputeLibReferenceUseCase.ReferenceConfig(true, LibReferenceOptions.PERMISSIONS or LibReferenceOptions.PACKAGES)
    val initial = checkNotNull(compute.buildIndex(config) {})
    packages = names.map(::installed).also {
      it[0].applicationInfo!!.enabled = false
      it[1].applicationInfo!!.enabled = false
    }
    source.getApplicationMap(true)
    val delta = compute.refreshIndex(initial, config, source.applicationRevision.value) {}
    val full = checkNotNull(compute.buildIndex(config) {})
    assertTrue(delta.complete)
    val matching = ComputeLibReferenceUseCase.MatchConfig(1, false)
    val rows = checkNotNull(compute.matchRules(delta, matching) {})
    assertEquals(compute.matchRules(full, matching) {}, rows)
    assertEquals(2, rows.size)
    for (row in rows) assertEquals(names, row.referredList.toList())
  }

  @Test
  fun identityChangesOnMissedUpdatesStateChangesAndReinstallButSurvivesReadFailure() {
    var pkg = installed("sample")
    var fail = false
    val source = LocalAppDataSource(readPackage = { _, _ -> pkg }) {
      check(!fail)
      listOf(pkg)
    }
    fun identity() = source.installationIdentity(source.getApplicationList().single())
    val first = identity()
    fail = true
    assertThrows(PackageListLoadException::class.java) { source.getApplicationList(true) }
    assertSame(first, identity())
    fail = false
    val stale = pkg
    pkg = installed("sample").apply { applicationInfo!!.splitSourceDirs = arrayOf("/feature.apk") }
    source.getApplicationList(true)
    val split = identity()
    assertNotSame(first, split)
    assertNotSame(split, source.installationIdentity(stale))
    pkg = installed("sample").apply {
      applicationInfo!!.splitSourceDirs = arrayOf("/feature.apk")
      applicationInfo!!.enabled = false
    }
    source.refreshPackageStates(setOf("sample"))
    val disabled = identity()
    assertNotSame(split, disabled)
    source.updateApplications(listOf(PackageChangeState.Removed("sample")))
    source.updateApplications(listOf(PackageChangeState.Added("sample")))
    assertNotSame(disabled, identity())
  }

  @Test
  fun revisionsTrackChangedFullPublicationsAndBroadcastsWithoutInvalidatingIdenticalRefreshes() {
    var packages = listOf(installed("one"), installed("two"))
    var fail = false
    val source = LocalAppDataSource {
      check(!fail)
      packages
    }
    source.getApplicationList()
    packages = listOf(installed("two"), installed("one"))
    source.getApplicationList(true)
    assertEquals(0L, source.applicationRevision.value)

    packages = listOf(installed("one").apply { lastUpdateTime = 123 }, installed("two"))
    source.getApplicationList(true)
    assertEquals(1L, source.applicationRevision.value)
    packages = listOf(
      installed("one").apply {
        lastUpdateTime = 123
        applicationInfo!!.splitSourceDirs = arrayOf("/split.apk")
      },
      installed("two")
    )
    source.getApplicationList(true)
    assertEquals(2L, source.applicationRevision.value)
    packages = listOf(installed("replacement"), installed("two"))
    source.getApplicationList(true)
    assertEquals(3L, source.applicationRevision.value)
    fail = true
    assertThrows(PackageListLoadException::class.java) { source.getApplicationList(true) }
    assertEquals(3L, source.applicationRevision.value)
    source.updateApplications(listOf(PackageChangeState.Removed("two")))
    assertEquals(4L, source.applicationRevision.value)
  }

  @Test
  @SdkSuppress(minSdkVersion = 35)
  fun archivedPackageRemainsVisibleWithoutAnInstalledApk() {
    val archived = object : PackageInfo() {
      override fun getArchiveTimeMillis() = 1L
    }.apply { packageName = "archived" }
    val source = LocalAppDataSource { listOf(archived) }
    assertSame(archived, source.getApplicationMap(false)["archived"])
  }

  @Test
  fun systemApkPathDoesNotProveInstallationAndDisabledAppsStayVisible() {
    fun systemApp(name: String, installed: Boolean) = PackageInfo().apply {
      packageName = name
      applicationInfo = ApplicationInfo().apply {
        sourceDir = "/system/app/$name.apk"
        enabled = false
        flags = ApplicationInfo.FLAG_SYSTEM or if (installed) ApplicationInfo.FLAG_INSTALLED else 0
      }
    }
    val source = LocalAppDataSource { listOf(systemApp("absent", false), systemApp("disabled", true)) }
    assertEquals(setOf("disabled"), source.getApplicationMap(false).keys)
  }

  private fun installed(name: String) = PackageInfo().apply {
    packageName = name
    applicationInfo = ApplicationInfo().apply {
      packageName = name
      flags = ApplicationInfo.FLAG_INSTALLED
      sourceDir = "/$name.apk"
    }
  }

  @Test
  fun aPartialFullScanIsNeverExposedAndAConfirmedMassRemovalCanStillPublish() {
    val complete = List(40) { installed("app.$it") }
    val partial = complete.take(2)
    var packages = complete
    var applications = complete
    var checks = 0
    lateinit var source: LocalAppDataSource
    source = LocalAppDataSource(
      hostPackage = "app.0",
      readInstalledApplications = {
        checks++
        assertSame(complete.first(), source.getApplicationMap()["app.0"])
        assertEquals(complete.size, source.getApplicationCount())
        applications.map { checkNotNull(it.applicationInfo) }
      }
    ) { packages }
    val previous = source.getApplicationList()
    assertEquals(0, checks)
    packages = partial
    assertThrows(PackageListLoadException::class.java) { source.getApplicationList(true) }
    assertSame(previous, source.getApplicationList())
    assertEquals(0L, source.applicationRevision.value)

    applications = partial
    assertEquals(partial, source.getApplicationList(true))
    assertEquals(1L, source.applicationRevision.value)
    assertEquals(2, checks)
    source.getApplicationMap(true)
    assertEquals(2, checks)
  }

  @Test
  fun aColdSystemOnlyEnumerationRetriesBeforePublishing() {
    val complete = listOf(installed("system"), installed("host"))
    var scans = 0
    val source = LocalAppDataSource(
      hostPackage = "host",
      readInstalledApplications = { complete.map { checkNotNull(it.applicationInfo) } }
    ) {
      if (++scans == 1) complete.take(1) else complete
    }
    assertEquals(complete, source.getApplicationList())
    assertEquals(2, scans)
    assertEquals(0L, source.applicationRevision.value)
  }

  @Test
  fun aJoiningRoomRefreshProtectsAnInFlightColdReadFromPartialResults() {
    val started = CountDownLatch(1)
    val release = CountDownLatch(1)
    val complete = List(40) { installed("app.$it") }
    var scans = 0
    val source = LocalAppDataSource(readInstalledApplications = { complete.map { checkNotNull(it.applicationInfo) } }) {
      if (++scans == 1) {
        started.countDown()
        assertTrue(release.await(10, TimeUnit.SECONDS))
        complete.take(2)
      } else {
        complete
      }
    }
    val capture = FutureTask { source.getApplicationList(true) }
    val sync = FutureTask { source.refreshApplicationMap(complete.mapTo(hashSetOf()) { it.packageName }) }
    Thread(capture).start()
    try {
      assertTrue(started.await(5, TimeUnit.SECONDS))
      startWaiting(sync)
    } finally {
      release.countDown()
    }
    assertEquals(complete, capture.get(5, TimeUnit.SECONDS))
    assertEquals(complete, sync.get(5, TimeUnit.SECONDS).values.toList())
    assertEquals(2, scans)
    assertEquals(0L, source.applicationRevision.value)
  }

  @Test
  fun overlappingRefreshesShareOneScanAndKeepWarmReadsAvailable() {
    val started = CountDownLatch(1)
    val release = CountDownLatch(1)
    var scans = 0
    val source = LocalAppDataSource {
      if (++scans == 1) {
        listOf(installed("old"))
      } else {
        started.countDown()
        assertTrue(release.await(10, TimeUnit.SECONDS))
        listOf(installed("new"))
      }
    }
    val previous = source.getApplicationList()
    val owner = FutureTask { source.getApplicationList(true) }
    Thread(owner).start()
    val follower = FutureTask { source.getApplicationMap(true) }
    try {
      assertTrue(started.await(5, TimeUnit.SECONDS))
      startWaiting(follower)
      val cancelled = FutureTask { source.getApplicationCount(true) }
      startWaiting(cancelled)
      cancelled.cancel(true)
      val warm = FutureTask { source.getApplicationList() }
      Thread(warm).start()
      assertSame(previous, warm.get(2, TimeUnit.SECONDS))
    } finally {
      release.countDown()
    }
    val refreshed = owner.get(5, TimeUnit.SECONDS)
    assertEquals("new", refreshed.single().packageName)
    assertSame(refreshed.single(), follower.get(5, TimeUnit.SECONDS)["new"])
    assertEquals(2, scans)
    source.getApplicationCount(true)
    assertEquals(3, scans)
  }

  @Test
  fun interruptingTheFirstReaderLetsTheWaitingReaderFinish() {
    val started = CountDownLatch(1)
    val release = CountDownLatch(1)
    var scans = 0
    val source = LocalAppDataSource {
      if (++scans == 1) {
        started.countDown()
        assertTrue(release.await(10, TimeUnit.SECONDS))
      }
      listOf(installed("ready"))
    }
    val owner = FutureTask { source.getApplicationList(true) }
    Thread(owner).start()
    val follower = FutureTask { source.getApplicationMap(true) }
    try {
      assertTrue(started.await(5, TimeUnit.SECONDS))
      startWaiting(follower)
      assertTrue(owner.cancel(true))
      assertEquals(setOf("ready"), follower.get(5, TimeUnit.SECONDS).keys)
      assertEquals(2, scans)
    } finally {
      release.countDown()
    }
  }

  @Test
  fun removalDuringEnumerationSurvivesRefreshAndLeavesOldSnapshotIntact() {
    val started = CountDownLatch(1)
    val release = CountDownLatch(1)
    val source = LocalAppDataSource {
      started.countDown()
      assertTrue(release.await(10, TimeUnit.SECONDS))
      listOf(installed("removed"), installed("kept"))
    }
    val initial = FutureTask { source.getApplicationMap() }
    Thread(initial).start()
    val changes = listOf(PackageChangeState.Removed("removed"))
    val removal = FutureTask { source.updateApplications(changes) }
    try {
      assertTrue(started.await(5, TimeUnit.SECONDS))
      startWaiting(removal)
    } finally {
      release.countDown()
    }
    assertEquals(changes, removal.get(5, TimeUnit.SECONDS))
    assertEquals(setOf("removed", "kept"), initial.get(5, TimeUnit.SECONDS).keys)
    assertEquals(setOf("kept"), source.getApplicationMap().keys)
    assertEquals("/kept.apk", source.getRandomApplicationInfo()?.sourceDir)
  }

  // Ensure the second operation has actually entered the blocked call before
  // releasing the fake PackageManager, even on a heavily loaded emulator.
  private fun startWaiting(task: FutureTask<*>) {
    val thread = Thread(task)
    thread.start()
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    while (thread.state != Thread.State.BLOCKED && thread.state != Thread.State.WAITING) {
      check(!task.isDone && System.nanoTime() < deadline) { "Operation did not overlap the scan" }
      Thread.sleep(1)
    }
  }

  @Test
  fun freshApplicationReadsOnlyTheTargetAndNeverPublishesAnExactLookup() {
    val original = installed("pkg")
    val fresh = installed("pkg").apply { lastUpdateTime = 123 }
    var scans = 0
    var cached = listOf(original)
    var direct: () -> PackageInfo = { fresh }
    val source = LocalAppDataSource(
      readPackage = { name, _ ->
        assertEquals("pkg", name)
        direct()
      },
      readInstalledPackages = {
        scans++
        cached
      }
    )
    val initial = source.getApplicationMap()
    assertSame(fresh, source.getFreshApplication("pkg"))
    assertEquals(1, scans)
    cached = listOf(fresh)
    direct = { installed("alias") }
    assertSame(fresh, source.getFreshApplication("pkg"))
    direct = { installed("pkg").apply { applicationInfo!!.flags = 0 } }
    assertSame(fresh, source.getFreshApplication("pkg"))
    direct = { throw SecurityException() }
    cached = emptyList()
    assertNull(source.getFreshApplication("pkg"))
    direct = { throw CancellationException() }
    assertThrows(CancellationException::class.java) { source.getFreshApplication("pkg") }
    assertEquals(4, scans)
    assertSame(initial, source.getApplicationMap())
    assertEquals(0L, source.applicationRevision.value)
    val failed = LocalAppDataSource(readPackage = { _, _ -> throw SecurityException() }) { error("No inventory") }
    assertThrows(PackageListLoadException::class.java) { failed.getFreshApplication("pkg") }
  }

  @Test
  fun warmBatchReadsOnlyChangedPackagesAndPublishesTogether() {
    var scans = 0
    var lookups = 0
    lateinit var source: LocalAppDataSource
    source = LocalAppDataSource(readPackage = { name, _ ->
      assertEquals(setOf("old"), source.getApplicationMap(false).keys)
      lookups++
      installed(name)
    }) {
      scans++
      listOf(installed("old"))
    }
    val previous = source.getApplicationMap(false)
    val batch = List(20) { PackageChangeState.Added("app.$it") } + PackageChangeState.Removed("old")
    assertEquals(batch, source.updateApplications(batch))
    assertEquals(1, scans)
    assertEquals(20, lookups)
    assertEquals(setOf("old"), previous.keys)
    assertEquals(20, source.getApplicationCount(false))
    assertEquals(batch.dropLast(1).map { it.packageName }, source.getApplicationList(false).map { it.packageName })
  }

  @Test
  fun failedLookupAndFailedFallbackKeepUnknownRowsAndPublishConfirmedChanges() {
    var scans = 0
    val source = LocalAppDataSource(readPackage = { _, _ -> throw SecurityException() }) {
      if (++scans > 1) throw SecurityException()
      listOf(installed("unknown"), installed("removed"))
    }
    source.getApplicationList(false)
    val removal = PackageChangeState.Removed("removed")
    assertEquals(listOf(removal), source.updateApplications(listOf(PackageChangeState.Replaced("unknown"), removal)))
    assertEquals(setOf("unknown"), source.getApplicationMap(false).keys)
    assertEquals(2, scans)
  }

  @Test
  fun failedRefreshKeepsLastCompleteCacheAndCanRetry() {
    val first = PackageInfo().apply {
      packageName = "first"
      applicationInfo = ApplicationInfo().apply {
        flags = ApplicationInfo.FLAG_INSTALLED
        sourceDir = "/first.apk"
      }
    }
    var scan: () -> List<PackageInfo> = { listOf(first) }
    val source = LocalAppDataSource { scan() }
    val cached = source.getApplicationList(false)
    val failure = SecurityException("Package manager unavailable")
    scan = { throw failure }

    assertSame(
      failure,
      assertThrows(PackageListLoadException::class.java) {
        source.getApplicationList(true)
      }.cause
    )
    assertEquals(cached, source.getApplicationList(false))
    assertEquals(mapOf("first" to first), source.getApplicationMap(false))

    scan = { emptyList() }
    assertEquals(emptyList<PackageInfo>(), source.getApplicationList(true))
    assertEquals(0, source.getApplicationCount(false))
  }
}
