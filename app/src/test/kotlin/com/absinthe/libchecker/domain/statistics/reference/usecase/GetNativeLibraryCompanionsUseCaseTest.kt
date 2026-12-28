package com.absinthe.libchecker.domain.statistics.reference.usecase

import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.list.AppListItemFactory
import com.absinthe.libchecker.domain.app.list.model.InstalledPackageState
import com.absinthe.libchecker.domain.app.model.AppInstallSource
import com.absinthe.libchecker.domain.app.model.PackageChangeState
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.rules.EmptyRuleCatalog
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import com.absinthe.libchecker.domain.statistics.reference.usecase.GetNativeLibraryCompanionsUseCase.Request
import com.absinthe.libchecker.domain.statistics.reference.usecase.GetNativeLibraryCompanionsUseCase.Result
import com.absinthe.libchecker.utils.extensions.getVersionCode
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GetNativeLibraryCompanionsUseCaseTest {
  @get:Rule
  val folder = TemporaryFolder()

  @Test
  fun repairedNativeFilesAndMissingSplitsInvalidatePreviousEvidence() {
    val base = folder.newFile("base.apk")
    ZipOutputStream(base.outputStream()).use { }
    val dir = folder.root.resolve("lib")
    val info = app("sample")
    val application = requireNotNull(info.applicationInfo).apply {
      uid = 12345
      enabled = true
      flags = ApplicationInfo.FLAG_INSTALLED
      sourceDir = base.path
      nativeLibraryDir = dir.path
    }
    val evidence = NativeReferenceEvidence()
    fun read() = evidence.read(info, "libtest.so", EmptyRuleCatalog, info) {}
    assertEquals(false, read())
    application.splitSourceDirs = arrayOf(folder.root.resolve("missing.apk").path)
    assertEquals(null, read())
    application.splitSourceDirs = null
    assertEquals(false, read())
    assertTrue(dir.mkdir())
    val target = dir.resolve("libtest.so")
    target.writeText("test")
    assertEquals(true, read())
    assertTrue(target.delete())
    assertEquals(false, read())
  }

  @Test
  fun componentsCommonInEveryAppRankBelowTheDistinctiveOne() {
    val withLibrary = List(8) { "library.app$it" }
    val others = List(92) { "other.app$it" }
    val result = find(
      withLibrary.mapIndexed { index, name ->
        app(name, services = if (index < 7) listOf(EXAMPLE, COMMON) else emptyList())
      } + others.mapIndexed { index, name ->
        app(name, services = listOfNotNull(EXAMPLE.takeIf { index == 0 }, COMMON.takeIf { index < 85 }))
      },
      withLibrary
    )

    assertEquals(8, result.libraryAppCount)
    assertEquals(92, result.otherAppCount)
    assertEquals(listOf(EXAMPLE, COMMON), result.companions.map { it.name })
    val example = result.companions.first()
    assertEquals(withLibrary.take(7).toSet(), example.withBoth)
    assertEquals(setOf("library.app7"), example.libraryOnly)
    assertEquals(setOf("other.app0"), example.componentOnly)
    assertEquals(8, example.libraryAppCount)
    assertEquals(92, example.otherAppCount)
    assertEquals(85, result.companions.last().componentOnly.size)
  }

  @Test
  fun anAppCountsOnceAndTypesStaySeparate() {
    val apps = listOf("app.one", "app.two").map {
      app(it, services = listOf(EXAMPLE, EXAMPLE), activities = listOf(EXAMPLE))
    }
    val result = find(apps, listOf("app.one", "app.two"))

    assertEquals(setOf(SERVICE, ACTIVITY), result.companions.map { it.type }.toSet())
    assertEquals(2, result.companions.size)
    assertTrue(result.companions.all { it.withBoth.size == 2 && it.otherAppCount == 0 })
  }

  @Test
  fun aComponentOfASingleLibraryAppIsKeptOnlyWhenNoSecondAppExists() {
    val apps = listOf(
      app("app.one", services = listOf(EXAMPLE)),
      app("app.two"),
      app("other.app", services = listOf(COMMON))
    )

    val result = find(apps, listOf("app.one", "app.two"))
    assertTrue(result.companions.isEmpty())
    assertEquals(EXAMPLE, result.singles.single().name)
    assertEquals(listOf(EXAMPLE), find(apps, listOf("app.one")).companions.map { it.name })
    assertTrue(find(apps, emptyList()).companions.isEmpty())
  }

  @Test
  fun unreadableAppsLeaveBothCountsOfTheirType() {
    val apps = listOf("app.one", "app.two", "app.three", "other.one", "other.two").map {
      app(it, services = listOf(EXAMPLE), activities = listOf(COMMON))
    }
    val result = find(apps, listOf("app.one", "app.two", "app.three"), unreadableServices = setOf("app.three", "other.two"))

    val service = result.companions.single { it.type == SERVICE }
    assertEquals(2, service.libraryAppCount)
    assertEquals(1, service.otherAppCount)
    assertTrue(service.libraryOnly.isEmpty())
    val activity = result.companions.single { it.type == ACTIVITY }
    assertEquals(3, activity.libraryAppCount)
    assertEquals(2, activity.otherAppCount)
  }

  @Test
  fun systemAppsFollowTheReferenceSetting() {
    val apps = listOf(
      app("app.one", services = listOf(EXAMPLE)),
      app("app.two", services = listOf(EXAMPLE)),
      app("system.app", services = listOf(EXAMPLE), system = true)
    )
    val library = listOf("app.one", "app.two")

    val hidden = find(apps, library, showSystemApps = false)
    assertEquals(0, hidden.otherAppCount)
    assertTrue(hidden.companions.single().componentOnly.isEmpty())
    val shown = find(apps, library)
    assertEquals(1, shown.otherAppCount)
    assertEquals(setOf("system.app"), shown.companions.single().componentOnly)
  }

  @Test
  fun declarationsWithHostPrefixAreNotCounterexamples() {
    val names = listOf("com.sdk", "two.app", "three.app")
    val result = find(names.map { app(it, services = listOf("com.sdk.SyncService")) }, names)
    val service = result.companions.single()
    assertEquals(names.toSet(), service.withBoth)
    assertTrue(service.libraryOnly.isEmpty())
  }

  @Test
  fun missingControlsRankAfterMeasuredDifferences() {
    val names = listOf("app.one", "app.two")
    val others = listOf("other.one", "other.two")
    val apps = (names + others).map {
      app(it, services = listOf(EXAMPLE), activities = if (it == "other.two") emptyList() else listOf(COMMON))
    }
    val result = find(apps, names, unreadableServices = others.toSet())
    assertEquals(ACTIVITY, result.companions.first().type)
    assertEquals(null, result.companions.last().shareDifference)
  }

  @Test
  fun unreadableNativeEvidenceIsNeitherANegativeNorACounterexample() = runBlocking {
    val names = listOf("one", "two", "missing", "other")
    val repo = FixedInstalledAppRepository(names.map { app(it, services = listOf(EXAMPLE)) }, emptySet())
    val result = GetNativeLibraryCompanionsUseCase(repo, ComputeLibReferenceUseCase(repo, EmptyRuleCatalog), EmptyRuleCatalog)
      .scan(Request("libtest.so", true)) { info, _ ->
        when (info.packageName) {
          "missing" -> null
          "other" -> false
          else -> true
        }
      }
    assertEquals(1, result.unknownCount)
    assertEquals(1, result.otherAppCount)
    assertEquals(setOf("other"), result.companions.single().componentOnly)
    assertEquals(setOf("one", "two"), result.membership.libraryPackages)
  }

  @Test
  fun missingApkCannotProveAbsence() = runBlocking {
    val repo = FixedInstalledAppRepository(listOf(app("missing")), emptySet())
    val result = GetNativeLibraryCompanionsUseCase(repo, ComputeLibReferenceUseCase(repo, EmptyRuleCatalog), EmptyRuleCatalog)
      .run { invoke(membership(Request("libtest.so", true))) }
    assertEquals(1, result.unknownCount)
    assertEquals(0, result.otherAppCount)
  }

  @Test
  fun differentVersionsCannotContributeComponentsToAnOlderScan() = runBlocking {
    val apps = listOf("one", "two", "changed").map { app(it, services = listOf(EXAMPLE)) }
    val original = FixedInstalledAppRepository(apps, emptySet())
    val repository = object : InstalledAppRepository by original {
      override fun getInstalledPackages(flags: Int): List<PackageInfo> = apps.take(2) +
        app("changed", services = listOf(EXAMPLE)).apply { lastUpdateTime = 1L }
    }
    val result = GetNativeLibraryCompanionsUseCase(repository, ComputeLibReferenceUseCase(repository, EmptyRuleCatalog), EmptyRuleCatalog)
      .scan(Request("libtest.so", true)) { _, _ -> true }
    val service = result.companions.single()
    assertEquals(setOf("one", "two"), service.withBoth)
    assertTrue(service.libraryOnly.isEmpty())
    assertEquals(setOf("changed"), result.unreadable[SERVICE])
  }

  @Test
  fun cancelledMembershipCheckStopsBeforeComponentsAreRead() {
    val original = FixedInstalledAppRepository(listOf(app("one")), emptySet())
    val repository = object : InstalledAppRepository by original {
      override fun getInstalledPackages(flags: Int): List<PackageInfo> = error("unexpected component scan")
    }
    assertThrows(CancellationException::class.java) {
      runBlocking {
        GetNativeLibraryCompanionsUseCase(repository, ComputeLibReferenceUseCase(repository, EmptyRuleCatalog), EmptyRuleCatalog)
          .scan(Request("libtest.so", true)) { _, _ -> throw CancellationException() }
      }
    }
  }

  @Test
  fun currentRowsAreReusedAndOnlyStaleOrMissingMembersAreRebuilt() = runBlocking {
    val fresh = app("current")
    val updated = app("updated").apply { lastUpdateTime = 42L }
    val added = app("new")
    val apps = listOf(fresh, updated, added)
    val result = find(apps, listOf("current", "updated"))
    val valid = row(fresh)
    val stale = row(updated).copy(lastUpdatedTime = 41L, versionName = "old")
    val requests = mutableListOf<String>()
    val resolver = ResolveNativeReferenceItemsUseCase(
      targetedPackages { name ->
        requests.add(name)
        apps.single { it.packageName == name }
      },
      rowFactory { info -> row(info) }
    )

    val rows = resolver(result.membership, setOf("current", "updated", "new"), listOf(valid, stale))
    assertEquals(listOf("updated", "new"), requests)
    assertEquals(listOf("current", "new", "updated"), rows.map { it.packageName })
    assertSame(valid, rows.first())
    assertEquals(42L, rows.last().lastUpdatedTime)
    assertEquals("current version", rows.last().versionName)
    assertEquals("old", stale.versionName)
  }

  @Test
  fun unavailableAndReplacedPackagesCannotLeakStaleRowsOrFailTheirPeers() = runBlocking {
    val names = listOf("removed", "updated", "unreadable", "valid")
    val apps = names.map { app(it) }
    val result = find(apps, names)
    val created = mutableListOf<String>()
    val resolver = ResolveNativeReferenceItemsUseCase(
      targetedPackages { name ->
        when (name) {
          "removed" -> null
          "updated" -> app(name).apply { lastUpdateTime = 123 }
          else -> app(name)
        }
      },
      rowFactory { info ->
        created.add(info.packageName)
        if (info.packageName == "unreadable") error("unavailable label")
        row(info)
      }
    )

    val rows = resolver(result.membership, names.toSet(), apps.map { row(it).copy(versionCode = -1) })
    assertEquals(listOf("unreadable", "valid"), created)
    assertEquals(listOf("valid"), rows.map { it.packageName })
    assertEquals(4, result.libraryAppCount)
  }

  @Test
  fun rebuildingMissingRowsPropagatesCancellation() {
    val result = find(listOf(app("cancel")), listOf("cancel"))
    val resolver = ResolveNativeReferenceItemsUseCase(targetedPackages { app(it) }, rowFactory { throw CancellationException() })
    assertThrows(CancellationException::class.java) {
      runBlocking { resolver(result.membership, result.membership.libraryPackages, emptyList()) }
    }
  }

  @Test
  fun fallbackPreservesSqliteBinaryOrderIncludingSupplementaryCharacters() = runBlocking {
    val apps = listOf("bmp", "supplementary", "new").map { app(it) }
    val result = find(apps, apps.map { it.packageName })
    val stored = listOf(row(apps[0]).copy(label = "\uE000"), row(apps[1]).copy(label = "😀"))
    val resolver = ResolveNativeReferenceItemsUseCase(targetedPackages { apps.last() }, rowFactory { row(it) })
    assertEquals(listOf("new", "bmp", "supplementary"), resolver(result.membership, result.membership.libraryPackages, stored).map { it.packageName })
  }

  @Test
  fun featureOnlyLibraryIsNeverACachedNegative() {
    val base = folder.newFile("base.apk")
    ZipOutputStream(base.outputStream()).use { }
    val feature = folder.newFile("split_feature.apk")
    ZipOutputStream(feature.outputStream()).use {
      it.putNextEntry(ZipEntry("lib/arm64-v8a/libfeature.so"))
      it.write(1)
      it.closeEntry()
    }
    val info = app("sample")
    requireNotNull(info.applicationInfo).apply {
      uid = 12345
      enabled = true
      flags = ApplicationInfo.FLAG_INSTALLED
      sourceDir = base.path
      splitSourceDirs = arrayOf(feature.path)
    }
    val evidence = NativeReferenceEvidence()
    // A host JVM without a platform ABI can return unknown, never "absent".
    repeat(2) { assertTrue(evidence.read(info, "libfeature.so", EmptyRuleCatalog, info) {} != false) }
  }

  @Test
  fun newInstallationIdentityInvalidatesAnOtherwiseIdenticalProofKey() {
    val base = folder.newFile("base.apk")
    val info = app("sample")
    requireNotNull(info.applicationInfo).apply {
      uid = 12345
      enabled = true
      flags = ApplicationInfo.FLAG_INSTALLED
      sourceDir = base.path
    }
    fun write(directory: String) {
      ZipOutputStream(base.outputStream()).use {
        it.putNextEntry(ZipEntry("$directory/arm64-v8a/libtest.so"))
        it.write(1)
        it.closeEntry()
      }
    }
    write("res")
    val evidence = NativeReferenceEvidence()
    val first = Any()
    val size = base.length()
    val modified = base.lastModified()
    assertEquals(false, evidence.read(info, "libtest.so", EmptyRuleCatalog, first) {})
    // Simulate rotating an installation token with identical artifact metadata.
    // The Android fixture also covers a real primary ABI change on one APK.
    write("lib")
    assertTrue(base.setLastModified(modified))
    assertEquals(size, base.length())
    assertEquals(modified, base.lastModified())
    assertEquals(false, evidence.read(info, "libtest.so", EmptyRuleCatalog, first) {})
    assertTrue(evidence.read(info, "libtest.so", EmptyRuleCatalog, Any()) {} != false)
  }

  @Test
  fun frozenSplitDeclarationsUseCompleteInstalledInfoOrStayUnknown() = runBlocking {
    val frozen = app("frozen").apply {
      requireNotNull(applicationInfo).apply {
        enabled = false
        splitSourceDirs = arrayOf("split_feature.apk")
      }
    }
    val other = app("other", services = listOf(EXAMPLE))
    val apps = listOf(frozen, other)
    val original = FixedInstalledAppRepository(apps, emptySet())
    val repository = object : InstalledAppRepository by original {
      override fun getPackageInfo(packageName: String, flags: Int, resolveFrozenArchiveInfo: Boolean): PackageInfo? {
        if (resolveFrozenArchiveInfo || flags != PackageManager.GET_SERVICES) return null
        return app(packageName, services = listOf(EXAMPLE)).apply {
          requireNotNull(applicationInfo).splitSourceDirs = frozen.applicationInfo?.splitSourceDirs
        }
      }
    }
    val result = GetNativeLibraryCompanionsUseCase(repository, ComputeLibReferenceUseCase(repository, EmptyRuleCatalog), EmptyRuleCatalog)
      .scan(Request("libtest.so", true)) { _, _ -> true }
    assertEquals(setOf("frozen", "other"), result.companions.single().withBoth)
    assertTrue("frozen" in result.unreadable[ACTIVITY].orEmpty())
  }

  @Test
  fun unknownOnlyMembershipStillAllowsRetryWithoutAnyRoomRows() = runBlocking {
    val repo = FixedInstalledAppRepository(listOf(app("single")), emptySet())
    val scanner = GetNativeLibraryCompanionsUseCase(repo, ComputeLibReferenceUseCase(repo, EmptyRuleCatalog), EmptyRuleCatalog)
    val request = Request("libtest.so", true)
    val incomplete = scanner.membership(request) { _, _ -> null }
    assertTrue(incomplete.canInspect)
    assertTrue(incomplete.libraryPackages.isEmpty())
    assertEquals(0, incomplete.otherAppCount)
    assertTrue(scanner.membership(request) { _, _ -> true }.canInspect)
    assertEquals(false, scanner.membership(request) { _, _ -> false }.canInspect)
  }

  @Test
  fun verifiedMembersSurviveAllStaleRoomRowsAndMetadataChanges() = runBlocking {
    val app = app("only").apply { lastUpdateTime = 42L }
    val repo = FixedInstalledAppRepository(listOf(app), emptySet())
    val scanner = GetNativeLibraryCompanionsUseCase(repo, ComputeLibReferenceUseCase(repo, EmptyRuleCatalog), EmptyRuleCatalog)
    val membership = scanner.membership(Request("libtest.so", true)) { _, _ -> true }
    val resolver = ResolveNativeReferenceItemsUseCase(targetedPackages { app }, rowFactory { row(it) })
    val rules = object : RuleSettingsRepository {
      override val remoteRepository = ""
      override fun selectRemoteRepository(repository: String) = Unit
      override var preferredRuleLanguage = "en"
      override val ruleLanguage = MutableStateFlow("en")
      override val activeRuleVersion = MutableStateFlow<Int?>(1)
    }
    val source = ObserveNativeReferenceAppsUseCase(scanner, resolver, EmptyRuleCatalog, rules)
    val inputs = ObserveNativeReferenceAppsUseCase.Inputs(0, true, 1)
    val current = row(app)
    val stale = current.copy(lastUpdatedTime = 40L)
    val stored = MutableStateFlow(listOf(stale))
    val states = source.rows(inputs, membership, stored).produceIn(this)
    try {
      withTimeout(5000) {
        val initial = states.receive()
        assertEquals(listOf(current), initial.items)
        assertTrue(requireNotNull(initial.membership).canInspect)
        stored.value = listOf(current.copy(features = 123))
        assertEquals(123, states.receive().items.single().features)
        stored.value = listOf(stale.copy(features = 123))
        val recovered = states.receive()
        assertSame(initial.membership, recovered.membership)
        assertEquals(listOf(current), recovered.items)
        rules.activeRuleVersion.value = 2
        assertEquals(false, source.isCurrent(inputs, true))
      }
    } finally {
      states.cancel()
    }
  }

  private fun row(info: PackageInfo) = LCItem(
    packageName = info.packageName,
    label = info.packageName,
    versionName = "current version",
    versionCode = info.getVersionCode(),
    installedTime = info.firstInstallTime,
    lastUpdatedTime = info.lastUpdateTime,
    isSystem = false,
    abi = 0,
    features = -1,
    targetApi = 35,
    variant = 0
  )

  private fun rowFactory(build: (PackageInfo) -> LCItem) = object : AppListItemFactory {
    override fun create(packageInfo: PackageInfo, delayInitFeatures: Boolean): LCItem {
      assertTrue(delayInitFeatures)
      return build(packageInfo)
    }
  }

  private fun targetedPackages(read: (String) -> PackageInfo?) = object : InstalledAppRepository by FixedInstalledAppRepository(emptyList(), emptySet()) {
    override fun getPackageInfo(packageName: String, flags: Int, resolveFrozenArchiveInfo: Boolean): PackageInfo? {
      assertEquals(0, flags)
      return read(packageName)
    }

    override fun getApplicationList(forceUpdate: Boolean): List<PackageInfo> = throw AssertionError("unexpected inventory scan")
    override fun getApplicationMap(forceUpdate: Boolean): Map<String, PackageInfo> = throw AssertionError("unexpected inventory scan")
  }

  private suspend fun GetNativeLibraryCompanionsUseCase.scan(
    request: Request,
    read: (PackageInfo, () -> Unit) -> Boolean?
  ): Result = invoke(membership(request, read))

  private fun find(
    apps: List<PackageInfo>,
    libraryPackages: List<String>,
    showSystemApps: Boolean = true,
    unreadableServices: Set<String> = emptySet()
  ): Result = runBlocking {
    val repository = FixedInstalledAppRepository(apps, unreadableServices)
    GetNativeLibraryCompanionsUseCase(repository, ComputeLibReferenceUseCase(repository, EmptyRuleCatalog), EmptyRuleCatalog)
      .scan(Request("libexample.so", showSystemApps)) { info, _ -> info.packageName in libraryPackages }
  }

  private fun app(
    name: String,
    services: List<String> = emptyList(),
    activities: List<String> = emptyList(),
    system: Boolean = false
  ) = PackageInfo().apply {
    packageName = name
    applicationInfo = ApplicationInfo().apply { flags = if (system) ApplicationInfo.FLAG_SYSTEM else 0 }
    this.services = services.map { ServiceInfo().apply { this.name = it } }.toTypedArray()
    this.activities = activities.map { ActivityInfo().apply { this.name = it } }.toTypedArray()
  }

  private companion object {
    const val EXAMPLE = "sdk.ExampleSyncService"
    const val COMMON = "sdk.CommonService"
  }
}

private class FixedInstalledAppRepository(
  private val apps: List<PackageInfo>,
  private val unreadableServices: Set<String>
) : InstalledAppRepository {
  override val applicationRevision = MutableStateFlow(0L)
  override val packageChanges: SharedFlow<List<PackageChangeState>> = MutableSharedFlow()

  override fun getApplicationList(forceUpdate: Boolean): List<PackageInfo> = apps

  override fun getInstalledPackages(flags: Int): List<PackageInfo> = if (flags == PackageManager.GET_SERVICES) {
    apps.filterNot { it.packageName in unreadableServices }
  } else {
    apps
  }

  override fun getApplicationMap(forceUpdate: Boolean): Map<String, PackageInfo> = apps.associateBy { it.packageName }

  override fun getApplicationCount(forceUpdate: Boolean): Int = apps.size

  override fun getRandomApplicationInfo(forceUpdate: Boolean): ApplicationInfo? = null

  override fun getApexPackageNames(): Set<String> = emptySet()

  override fun getPackageInfo(
    packageName: String,
    flags: Int,
    resolveFrozenArchiveInfo: Boolean
  ): PackageInfo? = null

  override fun isPackageInstalled(packageName: String): Boolean = false

  override fun isPackagePreinstalled(packageName: String): Boolean = false

  override fun getInstallSource(packageName: String): AppInstallSource? = null

  override fun getPermissions(packageName: String): List<String> = emptyList()

  override fun getPackageState(packageName: String): InstalledPackageState = InstalledPackageState(packageInfo = null, isFrozen = false)
}
