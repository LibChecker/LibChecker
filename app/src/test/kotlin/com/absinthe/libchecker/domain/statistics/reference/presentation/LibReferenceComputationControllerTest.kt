package com.absinthe.libchecker.domain.statistics.reference.presentation

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import com.absinthe.libchecker.constant.options.LibReferenceOptions
import com.absinthe.libchecker.domain.app.model.AppInstallSource
import com.absinthe.libchecker.domain.app.model.PackageChangeState
import com.absinthe.libchecker.domain.app.packageinfo.InstalledPackageState
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.app.repository.PackageListLoadException
import com.absinthe.libchecker.domain.rules.AndroidRuleIcon
import com.absinthe.libchecker.domain.rules.EmptyRuleCatalog
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.domain.rules.RuleInfo
import com.absinthe.libchecker.domain.statistics.reference.model.LibReferenceLoadingState
import com.absinthe.libchecker.domain.statistics.reference.repository.LibReferenceSettingsRepository
import com.absinthe.libchecker.domain.statistics.reference.repository.PermissionLabelResolver
import com.absinthe.libchecker.domain.statistics.reference.usecase.ComputeLibReferenceUseCase
import com.absinthe.libchecker.domain.statistics.reference.usecase.GetLibReferenceConfigUseCase
import com.absinthe.libchecker.domain.statistics.reference.usecase.GetLibReferenceIconPackagesUseCase
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield

class LibReferenceComputationControllerTest {

  @Test
  fun rematchingIncompleteActionsKeepsPackageRowsWithoutNewInventory() = runBlocking {
    var scans = 0
    val repository = FakeInstalledAppRepository(listOf(app("sample.app"))) { scans++ }
    val settings = FakeLibReferenceSettingsRepository().apply { options = LibReferenceOptions.PACKAGES or LibReferenceOptions.ACTION }
    val controller = LibReferenceComputationController(
      this,
      ComputeLibReferenceUseCase(repository, EmptyRuleCatalog),
      GetLibReferenceIconPackagesUseCase(repository),
      GetLibReferenceConfigUseCase(settings),
      PermissionLabelResolver { null },
      {}
    )
    repeat(2) {
      controller.match()
      val result = withTimeout(TEST_TIMEOUT_MILLIS) { controller.libReference.filterNotNull().first() }
      assertEquals("sample.app", result.rows.single().libName)
    }
    assertEquals(1, scans)
  }

  @Test
  fun rematchingAfterFullPublicationUsesNewPackagesExactlyOnce() = runBlocking {
    val targets = mutableListOf(app("old.sdk.app"))
    var scans = 0
    val repository = FakeInstalledAppRepository(targets) { scans++ }
    val settings = FakeLibReferenceSettingsRepository().apply { options = LibReferenceOptions.PACKAGES }
    val controller = LibReferenceComputationController(
      this,
      ComputeLibReferenceUseCase(repository, EmptyRuleCatalog),
      GetLibReferenceIconPackagesUseCase(repository),
      GetLibReferenceConfigUseCase(settings),
      PermissionLabelResolver { null },
      {}
    )
    suspend fun currentName() = withTimeout(TEST_TIMEOUT_MILLIS) {
      controller.libReference.filterNotNull().first().rows.single().libName
    }
    controller.compute()
    assertEquals("old.sdk", currentName())
    targets[0] = app("new.sdk.app")
    repository.applicationRevision.value++
    controller.match()
    assertEquals("new.sdk", currentName())
    controller.match()
    assertEquals("new.sdk", currentName())
    controller.refreshChangedApplications()
    assertEquals(2, scans)

    // Several publications while hidden collapse into one scan when collection resumes.
    repository.applicationRevision.value++
    targets[0] = app("latest.sdk.app")
    repository.applicationRevision.value++
    controller.refreshChangedApplications()
    controller.refreshChangedApplications()
    assertEquals("latest.sdk", currentName())
    assertEquals(3, scans)
  }

  @Test
  fun temporaryCategoryRescansWithoutChangingSavedOptions() = runBlocking {
    val repository = FakeInstalledAppRepository(listOf(app("common.sdk.one"), app("common.sdk.two"))) {}
    val settings = FakeLibReferenceSettingsRepository().apply { options = 0 }
    val controller = LibReferenceComputationController(
      this,
      ComputeLibReferenceUseCase(repository, EmptyRuleCatalog),
      GetLibReferenceIconPackagesUseCase(repository),
      GetLibReferenceConfigUseCase(settings),
      PermissionLabelResolver { null },
      {}
    )
    suspend fun names() = withTimeout(TEST_TIMEOUT_MILLIS) {
      controller.libReference.filterNotNull().first().rows.map { it.libName }
    }
    settings.setThreshold(1)
    controller.temporaryOptions = LibReferenceOptions.PACKAGES
    controller.match()
    assertEquals(listOf("common.sdk"), names())
    assertEquals(0, settings.options)
    controller.temporaryOptions = null
    controller.match()
    assertEquals(emptyList<String>(), names())
  }

  @Test
  fun failedLookupsRetryWithoutRescanningOrLosingConfirmedMisses() = runBlocking {
    val targets = mutableListOf(app("failed.sdk.one"), app("unknown.sdk.one"))
    var scans = 0
    val repository = FakeInstalledAppRepository(targets) { scans++ }
    val lookups = mutableListOf<String>()
    var failures = 2
    val catalog = object : RuleCatalog by EmptyRuleCatalog {
      override suspend fun getReferenceRule(name: String, type: Int, onIncomplete: () -> Unit): RuleInfo? {
        lookups.add(name)
        if (name == "unknown.sdk") return null
        if (failures-- > 0) {
          onIncomplete()
          return null
        }
        return RuleInfo(name, type, "Recovered", AndroidRuleIcon(42, false))
      }
    }
    val settings = FakeLibReferenceSettingsRepository().apply { options = LibReferenceOptions.PACKAGES }
    val controller = LibReferenceComputationController(
      this,
      ComputeLibReferenceUseCase(repository, catalog),
      GetLibReferenceIconPackagesUseCase(repository),
      GetLibReferenceConfigUseCase(settings),
      PermissionLabelResolver { null },
      {}
    )
    suspend fun result() = withTimeout(TEST_TIMEOUT_MILLIS) {
      controller.libReference.filterNotNull().first().rows.single { it.libName == "failed.sdk" }
    }
    controller.compute()
    assertNull(result().rule)
    controller.match()
    assertNull(result().rule)
    assertEquals(2, lookups.count { it == "failed.sdk" })
    assertEquals(1, scans)
    targets.add(app("failed.sdk.two"))
    repository.applicationRevision.value++
    controller.refreshChangedApplications()
    val recovered = result()
    assertEquals("Recovered", recovered.rule?.label)
    assertEquals(2, recovered.referredList.size)
    controller.match()
    assertEquals(recovered, result())
    assertEquals(3, lookups.count { it == "failed.sdk" })
    assertEquals(1, lookups.count { it == "unknown.sdk" })
  }

  @Test
  fun filtersReuseScanAndLazyMatchesUntilRulesOrScanOptionsChange() = runBlocking {
    var scans = 0
    val repository = FakeInstalledAppRepository(listOf(app("common.sdk.one"), app("common.sdk.two"), app("rare.sdk.one"))) { scans++ }
    val lookups = mutableListOf<String>()
    val catalog = object : RuleCatalog by EmptyRuleCatalog {
      override suspend fun getReferenceRule(name: String, type: Int, onIncomplete: () -> Unit): RuleInfo? {
        lookups.add(name)
        return if (name == "common.sdk") RuleInfo(name, type, "SDK", AndroidRuleIcon(42, false)) else null
      }
    }
    val settings = FakeLibReferenceSettingsRepository().apply { options = LibReferenceOptions.PACKAGES }
    val controller = LibReferenceComputationController(
      this,
      ComputeLibReferenceUseCase(repository, catalog),
      GetLibReferenceIconPackagesUseCase(repository),
      GetLibReferenceConfigUseCase(settings),
      PermissionLabelResolver { null },
      {}
    )
    suspend fun names() = withTimeout(TEST_TIMEOUT_MILLIS) {
      controller.libReference.filterNotNull().first().rows.map { it.libName }
    }
    settings.setThreshold(2)
    controller.compute()
    assertEquals(listOf("common.sdk"), names())
    assertEquals(listOf("common.sdk"), lookups)
    settings.setThreshold(1)
    settings.options = settings.options or LibReferenceOptions.ONLY_NOT_MARKED
    controller.match()
    assertEquals(listOf("rare.sdk"), names())
    settings.options = LibReferenceOptions.PACKAGES
    controller.match()
    assertEquals(listOf("common.sdk", "rare.sdk"), names())
    assertEquals(listOf("common.sdk", "rare.sdk"), lookups)
    settings.setThreshold(2)
    controller.match()
    assertEquals(listOf("common.sdk"), names())
    controller.invalidateRules()
    assertEquals(listOf("common.sdk"), names())
    assertEquals(listOf("common.sdk", "rare.sdk", "common.sdk"), lookups)
    assertEquals(1, scans)
    controller.releaseIndex()
    assertEquals(listOf("common.sdk"), names())
    controller.match()
    assertEquals(listOf("common.sdk"), names())
    assertEquals(2, scans)
    settings.options = 0
    controller.match()
    assertEquals(emptyList<String>(), names())
    assertEquals(3, scans)
  }

  @Test
  fun invalidationDuringLookupDiscardsStaleMatchWithoutRescanning() = runBlocking {
    var scans = 0
    val repository = FakeInstalledAppRepository(listOf(app("common.sdk.one"))) { scans++ }
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    var lookups = 0
    val catalog = object : RuleCatalog by EmptyRuleCatalog {
      override suspend fun getReferenceRule(name: String, type: Int, onIncomplete: () -> Unit): RuleInfo? {
        if (++lookups == 1) {
          entered.countDown()
          check(release.await(5, TimeUnit.SECONDS))
          return null
        }
        return RuleInfo(name, type, "Updated", AndroidRuleIcon(42, false))
      }
    }
    val settings = FakeLibReferenceSettingsRepository().apply { options = LibReferenceOptions.PACKAGES }
    val controller = LibReferenceComputationController(
      this,
      ComputeLibReferenceUseCase(repository, catalog),
      GetLibReferenceIconPackagesUseCase(repository),
      GetLibReferenceConfigUseCase(settings),
      PermissionLabelResolver { null },
      {}
    )
    controller.compute()
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS))
      controller.invalidateRules()
    } finally {
      release.countDown()
    }
    val result = withTimeout(TEST_TIMEOUT_MILLIS) { controller.libReference.filterNotNull().first() }
    assertEquals("Updated", result.rows.single().rule?.label)
    assertEquals(1, scans)
  }

  private fun app(name: String) = PackageInfo().apply {
    packageName = name
    applicationInfo = ApplicationInfo()
  }

  @Test
  fun failedScanCanRetryWithoutRepublishingPreviousResults() = runBlocking {
    for (failedCall in 1..2) {
      var calls = 0
      val repository = FakeInstalledAppRepository {
        if (++calls == failedCall) throw PackageListLoadException(IOException("Package scan failed"))
      }
      val state = MutableStateFlow<LibReferenceLoadingState>(LibReferenceLoadingState.Preparing)
      val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
      val controller = LibReferenceComputationController(
        scope,
        ComputeLibReferenceUseCase(repository, EmptyRuleCatalog),
        GetLibReferenceIconPackagesUseCase(repository),
        GetLibReferenceConfigUseCase(FakeLibReferenceSettingsRepository()),
        PermissionLabelResolver { null },
        updateLoadingState = { state.value = it }
      )
      try {
        if (failedCall == 2) {
          controller.compute()
          withTimeout(TEST_TIMEOUT_MILLIS) { controller.libReference.filterNotNull().first() }
        }
        controller.compute()
        withTimeout(TEST_TIMEOUT_MILLIS) { state.first { it == LibReferenceLoadingState.Failed } }
        assertNull(controller.libReference.value, message = "Failure must not publish a successful list that hides the retry page")
        controller.compute()
        val result = withTimeout(TEST_TIMEOUT_MILLIS) { controller.libReference.filterNotNull().first() }
        assertEquals(emptyList<Any>(), result.rows)
        assertEquals(failedCall + 1, calls)
      } finally {
        scope.cancel()
      }
    }
  }

  @Test
  fun completedReferenceResultIsReplayedToLateCollector() = runBlocking {
    val repository = FakeInstalledAppRepository()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val controller = LibReferenceComputationController(
      scope = scope,
      computeLibReferenceUseCase = ComputeLibReferenceUseCase(repository, EmptyRuleCatalog),
      getLibReferenceIconPackagesUseCase = GetLibReferenceIconPackagesUseCase(repository),
      getLibReferenceConfigUseCase = GetLibReferenceConfigUseCase(FakeLibReferenceSettingsRepository()),
      permissionLabelResolver = PermissionLabelResolver { null },
      updateLoadingState = {}
    )

    controller.compute()
    withTimeout(TEST_TIMEOUT_MILLIS) {
      while (controller.libReference.value == null) {
        yield()
      }
    }

    val replayedResult = withTimeout(TEST_TIMEOUT_MILLIS) {
      controller.libReference.filterNotNull().first()
    }

    assertEquals(emptyList<Any>(), replayedResult.rows)
    scope.cancel()
  }

  @Test
  fun replacementWaitsForCancelledPreparationAndOnlyPublishesLatestResult() = runBlocking {
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val secondEntered = CountDownLatch(1)
    val states = Collections.synchronizedList(mutableListOf<LibReferenceLoadingState>())
    var calls = 0
    val repository = FakeInstalledAppRepository {
      calls++
      if (calls == 1) {
        entered.countDown()
        check(release.await(5, TimeUnit.SECONDS))
      } else {
        secondEntered.countDown()
      }
    }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val controller = LibReferenceComputationController(
      scope,
      ComputeLibReferenceUseCase(repository, EmptyRuleCatalog),
      GetLibReferenceIconPackagesUseCase(repository),
      GetLibReferenceConfigUseCase(FakeLibReferenceSettingsRepository()),
      PermissionLabelResolver { null },
      states::add
    )
    try {
      controller.compute()
      assertTrue(entered.await(5, TimeUnit.SECONDS))
      assertEquals(listOf(LibReferenceLoadingState.Preparing), states.toList())
      controller.compute()
      assertFalse(secondEntered.await(100, TimeUnit.MILLISECONDS))
      assertEquals(1, calls)
      assertEquals(null, controller.libReference.value)
      release.countDown()
      withTimeout(TEST_TIMEOUT_MILLIS) {
        controller.libReference.filterNotNull().first()
      }
      assertEquals(2, calls)
      assertEquals(
        listOf(
          LibReferenceLoadingState.Preparing,
          LibReferenceLoadingState.Preparing,
          LibReferenceLoadingState.Matching(),
          LibReferenceLoadingState.Organizing()
        ),
        states.toList()
      )
    } finally {
      release.countDown()
      scope.cancel()
    }
  }

  @Test
  fun matchDuringNewScanWaitsForFreshIndex() = runBlocking {
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    var calls = 0
    val repository = FakeInstalledAppRepository {
      if (++calls == 2) {
        entered.countDown()
        check(release.await(5, TimeUnit.SECONDS))
      }
    }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val controller = LibReferenceComputationController(
      scope,
      ComputeLibReferenceUseCase(repository, EmptyRuleCatalog),
      GetLibReferenceIconPackagesUseCase(repository),
      GetLibReferenceConfigUseCase(FakeLibReferenceSettingsRepository()),
      PermissionLabelResolver { null },
      updateLoadingState = {}
    )
    try {
      controller.compute()
      withTimeout(TEST_TIMEOUT_MILLIS) { controller.libReference.filterNotNull().first() }
      controller.compute()
      assertTrue(entered.await(5, TimeUnit.SECONDS))
      controller.match()
      controller.invalidateRules()
      assertEquals(null, controller.libReference.value)
      release.countDown()
      val result = withTimeout(TEST_TIMEOUT_MILLIS) { controller.libReference.filterNotNull().first() }
      assertEquals(emptyList<Any>(), result.rows)
      assertEquals(2, calls)
    } finally {
      release.countDown()
      scope.cancel()
    }
  }

  private companion object {
    const val TEST_TIMEOUT_MILLIS = 5_000L
  }
}

private class FakeLibReferenceSettingsRepository : LibReferenceSettingsRepository {
  override val appListDisplayOptions = 0
  private var currentThreshold = 1
  override val threshold get() = currentThreshold
  override var options = 0
  override var treemapEnabled = false
  override var pinchHintShown = false
  override val showSystemApps = true
  override val colorfulRuleIcon = true
  override val thresholdValues: Flow<Int> = emptyFlow()
  override val showSystemAppsValues: Flow<Boolean> = emptyFlow()
  override val colorfulRuleIconValues: Flow<Boolean> = emptyFlow()

  override suspend fun setThreshold(threshold: Int) {
    currentThreshold = threshold
  }
}

private class FakeInstalledAppRepository(
  private val targets: List<PackageInfo> = emptyList(),
  private val onLoad: () -> Unit = {}
) : InstalledAppRepository {
  override val applicationRevision = MutableStateFlow(0L)
  override val packageChanges: SharedFlow<List<PackageChangeState>> = MutableSharedFlow()

  override fun getApplicationList(forceUpdate: Boolean): List<PackageInfo> {
    onLoad()
    return targets
  }

  override fun getInstalledPackages(flags: Int): List<PackageInfo> = emptyList()

  override fun getApplicationMap(forceUpdate: Boolean): Map<String, PackageInfo> = targets.associateBy { it.packageName }

  override fun getApplicationCount(forceUpdate: Boolean): Int = 0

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

  override fun getPackageState(packageName: String): InstalledPackageState {
    return InstalledPackageState(packageInfo = null, isFrozen = false)
  }
}
