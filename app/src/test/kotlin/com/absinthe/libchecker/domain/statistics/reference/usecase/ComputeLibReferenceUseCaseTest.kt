package com.absinthe.libchecker.domain.statistics.reference.usecase

import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.METADATA
import com.absinthe.libchecker.annotation.PERMISSION
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.constant.options.LibReferenceOptions
import com.absinthe.libchecker.domain.app.list.model.InstalledPackageState
import com.absinthe.libchecker.domain.app.model.AppInstallSource
import com.absinthe.libchecker.domain.app.model.PackageChangeState
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.rules.EmptyRuleCatalog
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComputeLibReferenceUseCaseTest {

  @Test
  fun eachNarrowBatchIsConsumedBeforeLoadingTheNextType() = runBlocking {
    val target = target("app.one")
    val service = target("app.one").apply {
      services = arrayOf(ServiceInfo().apply { name = "sdk.Service" })
    }
    val activity = target("app.one").apply {
      activities = arrayOf(ActivityInfo().apply { name = "sdk.Activity" })
    }
    val flagsSeen = mutableListOf<Int>()
    val progress = mutableListOf<Int>()
    val flags = listOf(
      PackageManager.GET_SERVICES,
      PackageManager.GET_ACTIVITIES,
      PackageManager.GET_RECEIVERS,
      PackageManager.GET_PROVIDERS,
      PackageManager.GET_PERMISSIONS,
      PackageManager.GET_META_DATA
    )
    val repository = FakeInstalledAppRepository(listOf(target), loadBatch = { flag ->
      assertEquals(flags[flagsSeen.size], flag)
      if (flagsSeen.isNotEmpty()) {
        assertTrue(progress.last() > 0)
        // If service consumption is deferred until after the activity query,
        // the expected service reference disappears.
        service.services = null
      }
      flagsSeen += flag
      when (flag) {
        PackageManager.GET_SERVICES -> listOf(service)
        PackageManager.GET_ACTIVITIES -> listOf(activity)
        else -> listOf(target)
      }
    })
    val index = ComputeLibReferenceUseCase(repository, EmptyRuleCatalog).buildIndex(
      config(ALL_BATCH_OPTIONS),
      progress::add
    )!!

    assertEquals(flags, flagsSeen)
    assertEquals(
      mapOf("sdk.Service" to SERVICE, "sdk.Activity" to ACTIVITY),
      index.snapshotReferences().associate { it.name to it.type }
    )
    assertEquals(listOf(0, 17, 34, 50, 67, 84, 100), progress)
  }

  @Test
  fun multipleTypesMatchSingleTypeResultsWithFilteringAndDeduplication() = runBlocking {
    val targets = listOf(
      target("app.one"),
      target("app.two"),
      target("system.app", true),
      PackageInfo().apply { packageName = "missing.application" }
    )
    val repository = FakeInstalledAppRepository(targets, loadBatch = { flag ->
      targets.map { base ->
        target(base.packageName).apply {
          if (flag == PackageManager.GET_SERVICES) {
            services = arrayOf("sdk.Service", "sdk.Service", "${base.packageName}.Own").map {
              ServiceInfo().apply { name = it }
            }.toTypedArray()
          } else {
            activities = arrayOf(ActivityInfo().apply { name = "sdk.Activity" })
          }
        }
      }
    })
    val useCase = ComputeLibReferenceUseCase(repository, EmptyRuleCatalog)
    for (showSystem in listOf(false, true)) {
      suspend fun entries(options: Int) = useCase.buildIndex(config(options, showSystem)) {}!!
        .snapshotReferences().associate { it.name to (it.type to it.packageNames) }
      val expected = entries(LibReferenceOptions.SERVICES) + entries(LibReferenceOptions.ACTIVITIES)
      assertEquals(expected, entries(LibReferenceOptions.SERVICES or LibReferenceOptions.ACTIVITIES))
      val packages = setOf("app.one", "app.two") + if (showSystem) setOf("system.app") else emptySet()
      assertEquals(mapOf("sdk.Service" to (SERVICE to packages)), entries(LibReferenceOptions.SERVICES))
    }
  }

  @Test
  fun missingBatchPackagesUseNarrowFrozenArchiveFallbackAndSkipMissingPackages() = runBlocking {
    val calls = mutableListOf<Pair<String, Int>>()
    val repository = FakeInstalledAppRepository(
      listOf(target("frozen.app"), target("removed.app")),
      fallback = { name, flags, resolveArchive ->
        assertTrue(resolveArchive)
        calls += name to flags
        if (name == "removed.app") {
          null
        } else {
          target(name).apply {
            services = arrayOf(ServiceInfo().apply { this.name = "sdk.Service" })
            activities = arrayOf(ActivityInfo().apply { this.name = "sdk.Activity" })
          }
        }
      }
    )
    val index = ComputeLibReferenceUseCase(repository, EmptyRuleCatalog).buildIndex(
      config(LibReferenceOptions.SERVICES or LibReferenceOptions.ACTIVITIES)
    ) {}!!
    assertEquals(
      listOf(
        "frozen.app" to PackageManager.GET_SERVICES,
        "removed.app" to PackageManager.GET_SERVICES,
        "frozen.app" to PackageManager.GET_ACTIVITIES,
        "removed.app" to PackageManager.GET_ACTIVITIES
      ),
      calls
    )
    assertEquals(setOf("sdk.Service", "sdk.Activity"), index.snapshotReferences().map { it.name }.toSet())
    assertTrue(index.snapshotReferences().all { it.packageNames == setOf("frozen.app") })
  }

  @Test
  fun cancellationBetweenTypesDoesNotLoadAnotherBatch() = runBlocking {
    val flags = mutableListOf<Int>()
    val repository = FakeInstalledAppRepository(listOf(target("app.one")), loadBatch = {
      flags += it
      emptyList()
    })
    var returned = false
    val job = launch {
      val scanJob = coroutineContext[Job]!!
      ComputeLibReferenceUseCase(repository, EmptyRuleCatalog).buildIndex(
        config(LibReferenceOptions.SERVICES or LibReferenceOptions.ACTIVITIES)
      ) { if (it == 50) scanJob.cancel() }
      returned = true
    }
    job.join()
    assertTrue(job.isCancelled)
    assertFalse(returned)
    assertEquals(listOf(PackageManager.GET_SERVICES), flags)
  }

  @Test
  fun cancellationDuringBatchLoadStopsBeforeFallbackOrProgress() = runBlocking {
    val flags = mutableListOf<Int>()
    val progress = mutableListOf<Int>()
    val job = launch {
      val scanJob = coroutineContext[Job]!!
      val repository = FakeInstalledAppRepository(listOf(target("app.one")), loadBatch = {
        flags += it
        scanJob.cancel()
        emptyList()
      }, fallback = { _, _, _ -> error("Cancelled scan must not resolve fallback") })
      ComputeLibReferenceUseCase(repository, EmptyRuleCatalog).buildIndex(config(ALL_BATCH_OPTIONS), progress::add)
    }
    job.join()
    assertTrue(job.isCancelled)
    assertEquals(listOf(PackageManager.GET_SERVICES), flags)
    assertEquals(listOf(0), progress)
  }

  @Test
  fun permissionMatchingPreservesThresholdCountsAndDescendingOrder() = runBlocking {
    val targets = listOf(target("app.one"), target("app.two"))
    val repository = FakeInstalledAppRepository(targets, loadBatch = {
      targets.mapIndexed { i, base ->
        target(base.packageName).apply {
          requestedPermissions = if (i == 0) arrayOf("common", "common", "rare", "") else arrayOf("common")
        }
      }
    })
    val useCase = ComputeLibReferenceUseCase(repository, EmptyRuleCatalog)
    val index = useCase.buildIndex(config(LibReferenceOptions.PERMISSIONS)) {}!!
    val result = useCase.matchRules(index, ComputeLibReferenceUseCase.MatchConfig(1, true)) {}!!
    assertEquals(listOf("common", "rare"), result.map { it.libName })
    assertEquals(listOf(2, 1), result.map { it.referredList.size })
    assertTrue(result.all { it.type == PERMISSION })
    assertEquals(
      listOf("common"),
      useCase.matchRules(index, ComputeLibReferenceUseCase.MatchConfig(2, false)) {}!!
        .map { it.libName }
    )
    index.clear()
    assertTrue(index.snapshotReferences().isEmpty())
  }

  @Test
  fun sameNameAcrossTypesKeepsDistinctPackagesAndThresholds() = runBlocking {
    val useCase = ComputeLibReferenceUseCase(
      FakeInstalledAppRepository(emptyList(), loadBatch = { emptyList() }),
      EmptyRuleCatalog
    )
    val builder = ComputeLibReferenceUseCase.ReferenceIndexBuilder()
    builder.addReference("shared", "one", PERMISSION)
    builder.addReference("shared", "one", PERMISSION)
    builder.addReference("shared", "two", METADATA)
    builder.addReference("shared", "three", METADATA)

    val index = builder.build()
    suspend fun match(threshold: Int) = useCase.matchRules(index, ComputeLibReferenceUseCase.MatchConfig(threshold, false)) {}!!
    assertEquals(
      mapOf(PERMISSION to setOf("one"), METADATA to setOf("two", "three")),
      match(1).associate { it.type to it.referredList }
    )
    assertEquals(METADATA, match(2).single().type)
  }

  @Test
  fun equalCountsHaveStableNameOrderAcrossInputChanges() = runBlocking {
    val names = (0 until 80).map { "permission.$it" }
    for (input in listOf(names, names.reversed(), names.take(40))) {
      val target = target("app.one").apply { requestedPermissions = input.toTypedArray() }
      val useCase = ComputeLibReferenceUseCase(
        FakeInstalledAppRepository(listOf(target), loadBatch = { listOf(target) }),
        EmptyRuleCatalog
      )
      val index = useCase.buildIndex(config(LibReferenceOptions.PERMISSIONS)) {}!!
      val result = useCase.matchRules(index, ComputeLibReferenceUseCase.MatchConfig(1, false)) {}!!
      assertEquals(input.sorted(), result.map { it.libName })
    }
  }

  @Test
  fun deltaMatchesFullIndexAfterAReplacementRetryAndRemoval() = runBlocking {
    val apps = MutableList(1000) { i ->
      target("org.app$i").apply { requestedPermissions = arrayOf("permission.$i") }
    }
    val lookups = mutableListOf<Pair<String, Int>>()
    var batches = 0
    var temporaryFailure = true
    val repository = FakeInstalledAppRepository(apps, {
      batches++
      apps
    }) { name, flags, _ ->
      lookups.add(name to flags)
      if (temporaryFailure && flags == PackageManager.GET_PERMISSIONS) null else apps.single { it.packageName == name }
    }
    val useCase = ComputeLibReferenceUseCase(repository, EmptyRuleCatalog)
    val config = config(ALL_BATCH_OPTIONS)
    val initial = checkNotNull(useCase.buildIndex(config) {})
    assertEquals(6, batches)
    apps[42] = target("org.app42").apply { requestedPermissions = arrayOf("replacement") }
    repository.applicationRevision.value++
    val partial = useCase.refreshIndex(initial, config, 1) {}
    assertEquals(6, lookups.size)
    assertTrue(lookups.all { it.first == "org.app42" })
    assertFalse(partial.complete)
    assertFalse(partial.snapshotReferences().any { it.name == "permission.42" })
    temporaryFailure = false
    val repaired = useCase.refreshIndex(partial, config, 1) {}
    assertEquals(7, lookups.size)
    assertEquals(PackageManager.GET_PERMISSIONS, lookups.last().second)
    assertTrue(repaired.complete)
    assertTrue(repaired === useCase.refreshIndex(repaired, config, 1) {})
    apps.removeAt(2)
    repository.applicationRevision.value++
    val removed = useCase.refreshIndex(repaired, config, 2) {}
    assertEquals(7, lookups.size)
    assertEquals(6, batches)
    val expected = checkNotNull(useCase.buildIndex(config) {})
    val match = ComputeLibReferenceUseCase.MatchConfig(1, false)
    val actual = checkNotNull(useCase.matchRules(removed, match) {})
    assertEquals(999, actual.size)
    assertEquals(useCase.matchRules(expected, match) {}, actual)
  }

  @Test
  fun largeMinorityUpdateUsesBatchesAndRetriesOnlyMissingEntries() = runBlocking {
    val apps = List(1000) { index ->
      target("example.$index", system = index < 400).apply { requestedPermissions = arrayOf("camera") }
    }
    val batches = mutableListOf<Int>()
    val individual = mutableListOf<Pair<String, Int>>()
    var omitPermission = false
    val useCase = ComputeLibReferenceUseCase(
      FakeInstalledAppRepository(apps, { flags ->
        batches += flags
        if (omitPermission && flags == PackageManager.GET_PERMISSIONS) apps.drop(1) else apps
      }) { name, flags, _ ->
        individual += name to flags
        if (omitPermission) null else apps.single { it.packageName == name }
      },
      EmptyRuleCatalog
    )
    val config = config(ALL_BATCH_OPTIONS)
    val visible = checkNotNull(useCase.buildIndex(config) {})
    val expectedBatches = batches.toList()
    batches.clear()
    val hidden = useCase.refreshIndex(visible, config.copy(showSystemApps = false), 0) {}
    assertEquals(600, hidden.snapshotReferences().single().packageNames.size)
    assertTrue(batches.isEmpty())
    omitPermission = true
    val partial = useCase.refreshIndex(hidden, config, 0) {}
    assertEquals(expectedBatches, batches)
    assertEquals(listOf("example.0" to PackageManager.GET_PERMISSIONS), individual)
    assertFalse(partial.complete)
    assertEquals(999, partial.snapshotReferences().single().packageNames.size)
    omitPermission = false
    val restored = useCase.refreshIndex(partial, config, 0) {}
    assertEquals(expectedBatches, batches)
    assertEquals(List(2) { "example.0" to PackageManager.GET_PERMISSIONS }, individual)
    assertTrue(restored.complete)
    assertEquals(visible.snapshotReferences().single().packageNames, restored.snapshotReferences().single().packageNames)
  }

  @Test
  fun hidingAndRestoringSystemAppsOnlyRequiresTheirOwnMembership() = runBlocking {
    val apps = List(50) { index ->
      target("example.$index", system = index == 0).apply { requestedPermissions = arrayOf("camera") }
    }
    var batches = 0
    val individual = mutableListOf<String>()
    val useCase = ComputeLibReferenceUseCase(
      FakeInstalledAppRepository(apps, {
        batches++
        apps
      }) { name, _, _ ->
        individual += name
        apps.single { it.packageName == name }
      },
      EmptyRuleCatalog
    )
    val config = config(LibReferenceOptions.PERMISSIONS)
    val all = checkNotNull(useCase.buildIndex(config) {})
    val hidden = useCase.refreshIndex(all, config.copy(showSystemApps = false), 0) {}
    assertEquals(49, hidden.snapshotReferences().single().packageNames.size)
    assertTrue(individual.isEmpty())
    val restored = useCase.refreshIndex(hidden, config, 0) {}
    assertEquals(all.snapshotReferences().single().packageNames, restored.snapshotReferences().single().packageNames)
    assertEquals(listOf("example.0"), individual)
    assertEquals(1, batches)
  }

  private fun target(name: String, system: Boolean = false) = PackageInfo().apply {
    packageName = name
    applicationInfo = ApplicationInfo().apply { flags = if (system) ApplicationInfo.FLAG_SYSTEM else 0 }
  }

  private fun config(options: Int, showSystem: Boolean = true) = ComputeLibReferenceUseCase.ReferenceConfig(showSystem, options)

  private companion object {
    const val ALL_BATCH_OPTIONS = LibReferenceOptions.SERVICES or LibReferenceOptions.ACTIVITIES or
      LibReferenceOptions.RECEIVERS or LibReferenceOptions.PROVIDERS or
      LibReferenceOptions.PERMISSIONS or LibReferenceOptions.METADATA
  }
}

private class FakeInstalledAppRepository(
  val targets: List<PackageInfo>,
  val loadBatch: (Int) -> List<PackageInfo> = { emptyList() },
  val fallback: (String, Int, Boolean) -> PackageInfo? = { _, _, _ -> null }
) : InstalledAppRepository {
  override val applicationRevision = MutableStateFlow(0L)
  override val packageChanges: SharedFlow<List<PackageChangeState>> = MutableSharedFlow()

  override fun getApplicationList(forceUpdate: Boolean): List<PackageInfo> {
    return targets
  }

  override fun getInstalledPackages(flags: Int): List<PackageInfo> = loadBatch(flags)

  override fun getApplicationMap(forceUpdate: Boolean): Map<String, PackageInfo> = targets.associateBy { it.packageName }

  override fun getApplicationCount(forceUpdate: Boolean): Int = 0

  override fun getRandomApplicationInfo(forceUpdate: Boolean): ApplicationInfo? = null

  override fun getApexPackageNames(): Set<String> = emptySet()

  override fun getPackageInfo(
    packageName: String,
    flags: Int,
    resolveFrozenArchiveInfo: Boolean
  ): PackageInfo? = fallback(packageName, flags, resolveFrozenArchiveInfo)

  override fun isPackageInstalled(packageName: String): Boolean = false

  override fun isPackagePreinstalled(packageName: String): Boolean = false

  override fun getInstallSource(packageName: String): AppInstallSource? = null

  override fun getPermissions(packageName: String): List<String> = emptyList()

  override fun getPackageState(packageName: String): InstalledPackageState {
    return InstalledPackageState(packageInfo = null, isFrozen = false)
  }
}
