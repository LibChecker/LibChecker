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
import com.absinthe.libchecker.annotation.SHARED_UID
import com.absinthe.libchecker.constant.options.LibReferenceOptions
import com.absinthe.libchecker.domain.app.model.AppInstallSource
import com.absinthe.libchecker.domain.app.model.PackageChangeState
import com.absinthe.libchecker.domain.app.packageinfo.InstalledPackageState
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.rules.AndroidRuleIcon
import com.absinthe.libchecker.domain.rules.BatchRuleCatalog
import com.absinthe.libchecker.domain.rules.EmptyRuleCatalog
import com.absinthe.libchecker.domain.rules.ReferenceRuleQuery
import com.absinthe.libchecker.domain.rules.ReferenceRuleResult
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.domain.rules.RuleInfo
import com.absinthe.libchecker.domain.statistics.reference.model.LibReferenceItem
import com.absinthe.libchecker.domain.statistics.reference.model.LibReferenceSearchLabels
import com.absinthe.libchecker.domain.statistics.reference.model.MultipleAppsIconItemDisplay
import com.absinthe.libchecker.domain.statistics.reference.model.ReferenceRow
import com.absinthe.libchecker.domain.statistics.reference.model.matchesSearchQuery
import com.absinthe.libchecker.domain.statistics.reference.repository.PermissionLabelResolver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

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
  fun batchRuleMatchingCachesOnlyCompleteRowsAndRetriesTheRest() = runBlocking {
    val target = target("app.one").apply {
      requestedPermissions = arrayOf("first", "second", "third")
    }
    val requested = mutableListOf<List<ReferenceRuleQuery>>()
    var failSecond = true
    val catalog = object : RuleCatalog by EmptyRuleCatalog, BatchRuleCatalog {
      override suspend fun getReferenceRules(queries: List<ReferenceRuleQuery>): List<ReferenceRuleResult> {
        requested.add(queries)
        return queries.map { query ->
          if (query.name == "second" && failSecond) {
            ReferenceRuleResult(null, false)
          } else {
            ReferenceRuleResult(RuleInfo(query.name, query.type, query.name, AndroidRuleIcon(1, false)), true)
          }
        }
      }
    }
    val useCase = ComputeLibReferenceUseCase(
      FakeInstalledAppRepository(listOf(target), loadBatch = { listOf(target) }),
      catalog
    )
    val index = useCase.buildIndex(config(LibReferenceOptions.PERMISSIONS)) {}!!
    val matching = ComputeLibReferenceUseCase.MatchConfig(1, false)
    val first = useCase.matchRules(index, matching) {}!!
    assertFalse(index.rulesComplete)
    assertEquals(listOf("first", null, "third"), first.map { it.rule?.label })
    assertEquals(setOf("first", "second", "third"), requested.removeAt(0).map { it.name }.toSet())
    assertTrue(requested.isEmpty())

    failSecond = false
    val retried = useCase.matchRules(index, matching) {}!!
    assertTrue(index.rulesComplete)
    assertEquals(listOf("first", "second", "third"), retried.map { it.rule?.label })
    assertEquals(listOf("second"), requested.single().map { it.name })
    assertEquals(retried, useCase.matchRules(index, matching) {}!!)
    assertTrue(requested.size == 1)
  }

  @Test
  fun sameNameAcrossTypesKeepsDistinctPackagesAndThresholds() = runBlocking {
    val useCase = ComputeLibReferenceUseCase(
      FakeInstalledAppRepository(emptyList(), loadBatch = { emptyList() }),
      EmptyRuleCatalog
    )
    val builder = ReferenceMembership.Builder()
    builder.addReference("shared", "one", PERMISSION)
    builder.addReference("shared", "one", PERMISSION)
    builder.addReference("shared", "two", METADATA)
    builder.addReference("shared", "three", METADATA)

    val index = ComputeLibReferenceUseCase.ReferenceIndex(builder.build())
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
  fun newInventoryInstancesKeepUnchangedReferencesAcrossMultipleRevisions() = runBlocking {
    val apps = MutableList(60) { target("example.$it").apply { requestedPermissions = arrayOf("old") } }
    val tokens = apps.associate { it.packageName to Any() }.toMutableMap()
    val reads = mutableListOf<String>()
    var batches = 0
    val source = FakeInstalledAppRepository(apps, {
      batches++
      apps
    }) { name, _, _ ->
      reads.add(name)
      apps.first { it.packageName == name }
    }
    val repository = object : InstalledAppRepository by source {
      override fun installationIdentity(info: PackageInfo) = tokens.getValue(info.packageName)
    }
    val useCase = ComputeLibReferenceUseCase(repository, EmptyRuleCatalog)
    val config = config(LibReferenceOptions.PERMISSIONS)
    val original = checkNotNull(useCase.buildIndex(config) {})
    for (i in apps.indices) {
      apps[i] = target("example.$i").apply { requestedPermissions = arrayOf("old") }
    }
    for (i in listOf(1, 3)) {
      tokens["example.$i"] = Any()
      apps[i].requestedPermissions = arrayOf("new")
      source.applicationRevision.value++
    }
    apps.removeAt(5)
    source.applicationRevision.value++
    val refreshed = useCase.refreshIndex(original, config, source.applicationRevision.value) {}
    assertEquals(1, batches)
    assertEquals(listOf("example.1", "example.3"), reads)
    val match = ComputeLibReferenceUseCase.MatchConfig(1, false)
    val full = checkNotNull(useCase.buildIndex(config) {})
    assertEquals(useCase.matchRules(full, match) {}, useCase.matchRules(refreshed, match) {})
    assertEquals(60, original.snapshotReferences().single().packageNames.size)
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
  fun membershipChangesReuseRulesWithoutChangingOldRowsOrKeepingStaleMatches() = runBlocking {
    val apps = mutableListOf(target("hit.sdk.a"), target("miss.sdk.a"), target("stable.sdk.a"))
    val lookups = mutableListOf<String>()
    var updated = false
    val catalog = object : RuleCatalog by EmptyRuleCatalog {
      override suspend fun getReferenceRule(name: String, type: Int, onIncomplete: () -> Unit): RuleInfo? {
        lookups.add(name)
        if (name != "hit.sdk" && !updated) return null
        return RuleInfo(name, type, if (updated) "New" else "Old", AndroidRuleIcon(42, false))
      }
    }
    val repository = FakeInstalledAppRepository(apps)
    val useCase = ComputeLibReferenceUseCase(repository, catalog)
    val config = config(LibReferenceOptions.PACKAGES)
    val matching = ComputeLibReferenceUseCase.MatchConfig(1, false)
    val original = checkNotNull(useCase.buildIndex(config) {})
    val before = checkNotNull(useCase.matchRules(original, matching) {})
    assertEquals(3, lookups.size)
    apps.add(target("hit.sdk.b"))
    apps.add(target("miss.sdk.b"))
    repository.applicationRevision.value++
    val delta = useCase.refreshIndex(original, config, 1) {}
    val after = checkNotNull(useCase.matchRules(delta, matching) {})
    assertEquals(3, lookups.size)
    assertEquals(listOf(2, 2, 1), after.map { it.referredList.size })
    assertTrue(before.all { it.referredList.size == 1 })
    assertTrue(before.last() === after.last())
    assertEquals(listOf("Old", null, null), after.map { it.rule?.label })
    updated = true
    delta.invalidateRules()
    val fresh = checkNotNull(useCase.matchRules(delta, matching) {})
    assertTrue(fresh.all { it.rule?.label == "New" })
    assertEquals(6, lookups.size)
  }

  @Test
  fun frozenArchiveFailureRetainsSystemEvidenceOnDeltaAndFullRead() = runBlocking {
    val apps = mutableListOf(target("same.one"), target("same.two"))
    val calls = mutableListOf<Boolean>()
    var available = true
    fun systemInfo() = target("same.one").apply {
      requestedPermissions = arrayOf("CAMERA")
      services = arrayOf(ServiceInfo().apply { name = "other.Service" })
    }
    val repository = FakeInstalledAppRepository(apps, { listOf(systemInfo(), apps.last()) }) { _, _, resolve ->
      calls.add(resolve)
      if (resolve || !available) null else systemInfo()
    }
    val useCase = ComputeLibReferenceUseCase(repository, EmptyRuleCatalog)
    val config = config(LibReferenceOptions.PERMISSIONS or LibReferenceOptions.SERVICES)
    val original = checkNotNull(useCase.buildIndex(config) {})
    apps[0] = target("same.one").apply { applicationInfo!!.enabled = false }
    repository.applicationRevision.value++
    val delta = useCase.refreshIndex(original, config, 1) {}
    assertTrue(delta.complete)
    assertEquals(listOf(true, false, true, false), calls)
    val full = checkNotNull(useCase.buildIndex(config) {})
    val matching = ComputeLibReferenceUseCase.MatchConfig(1, false)
    assertEquals(useCase.matchRules(full, matching) {}, useCase.matchRules(delta, matching) {})
    assertEquals(2, delta.snapshotReferences().size)
    available = false
    apps[0] = target("same.one").apply { applicationInfo!!.enabled = false }
    repository.applicationRevision.value++
    val failed = useCase.refreshIndex(delta, config, 2) {}
    assertFalse(failed.complete)
    assertEquals(setOf(SERVICE, PERMISSION), failed.membership.failures.keys)
    available = true
    val repaired = useCase.refreshIndex(failed, config, 2) {}
    assertTrue(repaired.complete)
    assertEquals(useCase.matchRules(full, matching) {}, useCase.matchRules(repaired, matching) {})
  }

  @Test
  fun previewsKeepTheFirstFourAvailablePackagesAndSearchTheDisplayedUid() {
    val reads = mutableListOf<String>()
    val first = target("first").apply { applicationInfo = null }
    val fallbackApp = target("fallback").apply { applicationInfo!!.uid = 12345 }
    val repository = FakeInstalledAppRepository(listOf(first, target("third"), target("fourth"))) { name, _, _ ->
      reads += name
      fallbackApp.takeIf { name == "fallback" }
    }
    val lookup = GetLibReferenceIconPackagesUseCase(repository).snapshot()
    val members = linkedSetOf("missing", "first", "fallback", "third", "fourth", "fifth")
    val row = ReferenceRow.from(LibReferenceItem("shared", null, members, SHARED_UID), lookup) { error("Unexpected permission read") }
    assertSame(members, row.referredList)
    assertEquals(listOf("missing", "fallback"), reads)
    assertEquals(listOf("first", "fallback", "third", "fourth"), row.iconPackages.map { it.packageName })
    fallbackApp.applicationInfo!!.uid = 99999
    val display = MultipleAppsIconItemDisplay.create(row, "Unknown", "Package")
    assertEquals("UID 12345", display.label)
    assertTrue(row.matchesSearchQuery(display.label, LibReferenceSearchLabels()))
    assertFalse(row.matchesSearchQuery("99999", LibReferenceSearchLabels()))
    assertEquals("6", display.count)
  }

  @Test
  fun permissionRowsResolveOnlyTheLabelAndKeepTheirMembership() {
    val item = LibReferenceItem("android.permission.CAMERA", null, setOf("one", "two"), PERMISSION)
    val row = ReferenceRow.from(item, { error("Unexpected icon lookup") }, PermissionLabelResolver { "拍摄照片" })
    assertSame(item.referredList, row.referredList)
    assertFalse(row.showsAppIcons)
    assertTrue(row.matchesSearchQuery("照片", LibReferenceSearchLabels()))
    assertTrue(row.matchesSearchQuery("camera", LibReferenceSearchLabels()))
  }

  @Test
  fun collidingNamesChooseTheSamePreviewAfterInsertionRemovalAndReordering() = runBlocking {
    val names = listOf("AaAaAa", "AaAaBB", "AaBBAa", "AaBBBB", "BBAaAa").map { "same.sdk.$it" }
    assertEquals(1, names.map { it.hashCode() }.distinct().size)
    val apps = names.drop(1).map { target(it) }.toMutableList()
    val repository = FakeInstalledAppRepository(apps)
    val icons = GetLibReferenceIconPackagesUseCase(repository)
    val useCase = ComputeLibReferenceUseCase(repository, EmptyRuleCatalog)
    val config = config(LibReferenceOptions.PACKAGES)
    var index = checkNotNull(useCase.buildIndex(config) {})
    fun preview(current: ComputeLibReferenceUseCase.ReferenceIndex): List<String> {
      val lookup = icons.snapshot()
      return lookup(current.snapshotReferences().single().packageNames).map { it.packageName }
    }
    apps.add(0, target(names.first()))
    repeat(3) { step ->
      if (step == 1) apps.reverse()
      if (step == 2) apps.removeAt(0)
      val revision = ++repository.applicationRevision.value
      index = useCase.refreshIndex(index, config, revision) {}
      val rebuilt = checkNotNull(useCase.buildIndex(config) {})
      assertEquals(preview(rebuilt), preview(index))
      assertEquals(names.take(4), preview(index))
    }
  }

  @Test
  fun mixedDeltaPreservesPreviewOrderAndCancelledChangesLeaveOldMembershipIntact() = runBlocking {
    val apps = MutableList(20) { target("same.sdk.$it") }
    val repository = FakeInstalledAppRepository(apps)
    val useCase = ComputeLibReferenceUseCase(repository, EmptyRuleCatalog)
    val config = config(LibReferenceOptions.PACKAGES)
    val original = checkNotNull(useCase.buildIndex(config) {})
    val previous = original.snapshotReferences().single().packageNames.toList()
    val removed = apps.removeAt(4).packageName
    val additions = listOf("same.sdk.BB", "same.sdk.Aa", "new.sdk.BB", "new.sdk.Aa")
    apps.addAll(additions.map { target(it) })
    repository.applicationRevision.value++
    val cancelled = launch {
      val job = coroutineContext[Job]!!
      useCase.refreshIndex(original, config, 1) { if (it == 100) job.cancel() }
      error("Cancelled scan published a result")
    }
    cancelled.join()
    assertTrue(cancelled.isCancelled)
    val delta = useCase.refreshIndex(original, config, 1) {}
    val expected = HashSet<String>()
    for (name in previous) if (name != removed) expected.add(name)
    for (name in additions.take(2)) expected.add(name)
    val entries = delta.snapshotReferences().associateBy { it.name }
    val actual = entries.getValue("same.sdk").packageNames
    assertEquals(expected.sorted(), actual.toList())
    assertEquals("found", hashMapOf<Set<String>, String>(actual to "found")[expected])
    assertEquals(additions.takeLast(2).sorted(), entries.getValue("new.sdk").packageNames.toList())
    assertEquals(previous, original.snapshotReferences().single().packageNames.toList())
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

  @Test
  fun progressIsDistinctAcrossLargeScansAndMatching() = runBlocking {
    val targets = List(301) { target("pkg$it.app") }
    val useCase = ComputeLibReferenceUseCase(FakeInstalledAppRepository(targets), EmptyRuleCatalog)
    val scanning = mutableListOf<Int>()
    val matching = mutableListOf<Int>()
    val index = checkNotNull(useCase.buildIndex(config(LibReferenceOptions.PACKAGES), scanning::add))
    val rows = useCase.matchRules(index, ComputeLibReferenceUseCase.MatchConfig(1, false), matching::add)

    assertEquals(targets.size, rows?.size)
    assertEquals((0..100).toList(), scanning)
    assertEquals(scanning, matching)
  }

  @Test
  fun repeatedMembersKeepTypeAndPreviewOrderWhenPromoted() {
    val packages = List(24) { "app.$it" }
    val builder = ReferenceMembership.Builder()
    builder.addReference("shared", packages.first(), ACTIVITY)
    val expected = HashSet<String>()
    for (name in packages) {
      expected.add(name)
      repeat(2) { builder.addReference("shared", name, SERVICE) }
    }
    val entries = builder.build().snapshotReferences().associateBy { it.type }
    assertEquals(setOf(packages.first()), entries.getValue(ACTIVITY).packageNames)
    assertEquals(expected.sorted(), entries.getValue(SERVICE).packageNames.toList())
  }

  private fun target(name: String, system: Boolean = false) = PackageInfo().apply {
    packageName = name
    applicationInfo = ApplicationInfo().apply {
      enabled = true
      flags = if (system) ApplicationInfo.FLAG_SYSTEM else 0
    }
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
