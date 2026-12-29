package com.absinthe.libchecker.appfunctions

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.CancellationSignal
import androidx.appfunctions.AppFunctionElementNotFoundException
import androidx.appfunctions.ExecuteAppFunctionRequest
import androidx.appfunctions.ExecuteAppFunctionResponse
import androidx.appfunctions.internal.AppFunctionInventory
import androidx.appfunctions.metadata.AppFunctionMetadata
import androidx.room3.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.data.app.AndroidAppListItemFactory
import com.absinthe.libchecker.data.snapshot.LocalSnapshotRepository
import com.absinthe.libchecker.data.snapshot.ProtoSnapshotArchiveCodec
import com.absinthe.libchecker.data.snapshot.RoomSnapshotHistoryReader
import com.absinthe.libchecker.database.LCDatabase
import com.absinthe.libchecker.database.RulesRepository
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.database.entity.SnapshotDiffStoringItem
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinBuildMetadata
import com.absinthe.libchecker.domain.app.feature.FeatureUpdate
import com.absinthe.libchecker.domain.app.feature.Features
import com.absinthe.libchecker.domain.app.feature.PackageFeatureEvidence
import com.absinthe.libchecker.domain.app.list.AppListItemFactory
import com.absinthe.libchecker.domain.app.model.AppInstallSource
import com.absinthe.libchecker.domain.app.repository.AppListRepository
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.rules.CloudRulesRepository
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.domain.snapshot.SnapshotHistoryReader
import com.absinthe.libchecker.domain.snapshot.SnapshotItemFactory
import com.absinthe.libchecker.domain.snapshot.SnapshotRead
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonLists
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotDiffsUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotItemsUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotListsUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotWithInstalledAppsUseCase
import com.absinthe.libchecker.domain.snapshot.detail.usecase.SnapshotDetailSectionBuilder
import com.absinthe.libchecker.domain.snapshot.track.usecase.CompareTrackedSnapshotListsUseCase
import com.absinthe.libchecker.domain.statistics.reference.usecase.ComputeLibReferenceUseCase
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.function.Consumer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.Koin
import org.koin.core.KoinApplication
import org.koin.core.component.KoinComponent
import org.koin.core.context.GlobalContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 36)
class AppFunctionQueriesTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private lateinit var container: KoinApplication
  private lateinit var service: TestService
  private val constructedPackages = mutableListOf<String>()
  private var installSource: AppInstallSource? = null
  private var featureUpdate: FeatureUpdate? = null
  private lateinit var database: LCDatabase
  private var disappearOnRead: Long? = null
  private var keepTimestamp = false
  private var cancelComparison = false
  private var liveRows: Map<String, SnapshotRead>? = null
  private val scanned = ConcurrentLinkedQueue<String>()

  private val packages = listOf(
    packageInfo("test.z", "Other"),
    packageInfo("test.a", "Target system", system = true),
    packageInfo("test.c", "Target C"),
    packageInfo("test.b", "Target B")
  )
  private var inventory = packages
  private var nextInventory: List<PackageInfo>? = null
  private val inventoryReads = mutableListOf<Boolean>()
  private val metadataReads = mutableListOf<String>()

  @Before
  fun setUp() {
    val revision = MutableStateFlow(0L)
    val installed = fake<InstalledAppRepository> { method, args ->
      when (method) {
        "getApplicationRevision" -> revision

        "installationIdentity" -> args[0]

        "getFreshApplication" -> {
          val name = args[0] as String
          checkNotNull(liveRows)[name]?.let { packageInfo(name, it.item.label) }
        }

        "getApplicationMap" -> {
          checkNotNull(liveRows).mapValues { (name, read) -> packageInfo(name, read.item.label) }
        }

        "getApplicationList" -> {
          inventoryReads.add(args[0] as Boolean)
          val captured = inventory
          inventory = nextInventory ?: captured
          captured
        }

        "getInstalledPackages" -> inventory

        "getPackageInfo" -> {
          val flags = args[1] as Int
          if (flags == PackageManager.GET_META_DATA) metadataReads.add(args[0] as String)
          if (flags == PackageManager.GET_PERMISSIONS) {
            return@fake inventory.firstOrNull { it.packageName == args[0] }
          }
          val info = if (flags == PackageManager.GET_META_DATA && args[0] != context.packageName) {
            val row = inventory.firstOrNull { it.packageName == args[0] } ?: return@fake null
            PackageInfo().apply {
              packageName = row.packageName
              longVersionCode = row.longVersionCode
              firstInstallTime = row.firstInstallTime
              lastUpdateTime = row.lastUpdateTime
              applicationInfo = row.applicationInfo
            }
          } else {
            context.packageManager.getPackageInfo(context.packageName, flags)
          }
          info.apply {
            applicationInfo = ApplicationInfo(applicationInfo!!).apply {
              metaData = if (flags and PackageManager.GET_META_DATA != 0) {
                Bundle().apply {
                  putBoolean("xposedmodule", true)
                  putString("org.chromium.webapk.shell_apk.test", "test")
                  putString("com.android.stamp.type", "STAMP_TYPE_DISTRIBUTION_APK")
                  putString("com.android.stamp.source", "https://play.google.com/store")
                }
              } else {
                null
              }
            }
          }
        }

        "getInstallSource" -> installSource

        else -> error("Unexpected installed-app operation: $method")
      }
    }
    val appList = fake<AppListRepository> { method, args ->
      check(method == "updateFeatures")
      featureUpdate = (args[0] as List<*>).single() as FeatureUpdate
      Unit
    }
    database = Room.inMemoryDatabaseBuilder(context, LCDatabase::class.java).build()
    val dao = database.lcDao()
    runBlocking {
      for (timestamp in listOf(1L, 2L)) {
        dao.insert(TimeStampItem(timestamp, null, null))
        dao.insert(snapshot(timestamp))
      }
    }
    val local = LocalSnapshotRepository(dao)
    val snapshots = object : SnapshotRepository by local {
      private suspend fun beforeRead(timestamp: Long) {
        if (cancelComparison) throw CancellationException("test cancellation")
        if (timestamp == disappearOnRead) {
          if (keepTimestamp) dao.deleteSnapshots(timestamp) else dao.deleteSnapshot(timestamp)
        }
      }

      override suspend fun getComparisonCandidates(oldTimestamp: Long, newTimestamp: Long, onlyPackage: String?): SnapshotComparisonLists? {
        beforeRead(oldTimestamp)
        beforeRead(newTimestamp)
        return local.getComparisonCandidates(oldTimestamp, newTimestamp, onlyPackage)
      }

      override suspend fun getComparisonKeys(timestamp: Long, onlyPackage: String?) = run {
        beforeRead(timestamp)
        local.getComparisonKeys(timestamp, onlyPackage)
      }
    }
    val compareItems = CompareSnapshotItemsUseCase()
    val compare = CompareSnapshotDiffsUseCase(
      snapshots,
      CompareTrackedSnapshotListsUseCase(snapshots, CompareSnapshotListsUseCase(compareItems)),
      CompareSnapshotWithInstalledAppsUseCase(
        context.packageManager,
        installed,
        fake<SnapshotItemFactory> { _, args ->
          val name = (args[1] as PackageInfo).packageName
          scanned.add(name)
          checkNotNull(liveRows).getValue(name)
        },
        compareItems,
        ProtoSnapshotArchiveCodec()
      ) { byteArrayOf() }
    )
    container = koinApplication {
      modules(
        module {
          single<InstalledAppRepository> { installed }
          single<SnapshotHistoryReader> { RoomSnapshotHistoryReader(database) }
          single { compare }
          single { GlobalContext.get().get<SnapshotDetailSectionBuilder>() }
          single { ComputeLibReferenceUseCase(installed, RulesRepository) }
          single<AppListRepository> { appList }
          single<RuleCatalog> { RulesRepository }
          single<CloudRulesRepository> {
            fake { method, _ ->
              check(method == "getLocalVersion")
              48
            }
          }
          single<AppListItemFactory> {
            object : AppListItemFactory {
              override fun create(packageInfo: PackageInfo, delayInitFeatures: Boolean): LCItem {
                constructedPackages.add(packageInfo.packageName)
                if (packageInfo.packageName == context.packageName) {
                  return AndroidAppListItemFactory(context).create(packageInfo, delayInitFeatures)
                }
                return LCItem(
                  packageInfo.packageName, packageInfo.applicationInfo!!.nonLocalizedLabel.toString(),
                  "1", 1L, 0L, 0L,
                  packageInfo.applicationInfo!!.flags and ApplicationInfo.FLAG_SYSTEM != 0,
                  0, 0, 36, 0
                )
              }
            }
          }
        }
      )
    }
    service = TestService(context, container.koin)
  }

  @After
  fun tearDown() {
    container.close()
    database.close()
  }

  @Test
  fun featureQueryKeepsMetadataDetectionsAndCachedBits() = runBlocking {
    val expectedBits = Features.PWA or Features.XPOSED_MODULE or Features.PLAY_SIGNING
    val result = service.analyzeApp(context.packageName, category = "features")
    val names = result.evidence.map { it.name }.toSet()
    assertTrue(names.containsAll(setOf("pwa", "xposed", "play_signing")))
    assertTrue("install_source" !in names)
    val update = checkNotNull(featureUpdate)
    assertEquals(context.packageName, update.packageName)
    assertEquals(expectedBits, update.storedFlags and expectedBits)
  }

  @Test
  fun featureQueryReportsInitiatorOnlyWhenAnInstallerIsRecorded() = runBlocking {
    val source = AppInstallSource("test.initiator", "test.requester", "test.installer")
    installSource = source
    val known = service.analyzeApp(context.packageName, category = "features")
    assertEquals(
      EvidenceRecord("features", "install_source", "test.initiator", ""),
      known.evidence.single { it.name == "install_source" }
    )

    installSource = source.copy(installingPackageName = null)
    val unknown = service.analyzeApp(context.packageName, category = "features")
    assertTrue(unknown.evidence.none { it.name == "install_source" })
  }

  @Test
  fun featureQueryReportsActualBuildVersionsAndNotR8AsAgp() {
    val facts = PackageFeatureEvidence(
      flags = Features.KOTLIN_USED or Features.JETPACK_COMPOSE,
      kotlin = KotlinBuildMetadata(kotlinVersion = "2.1.20", gradleVersion = "8.13"),
      compose = "1.8.0",
      r8 = setOf("9.5.28")
    )
    val records = facts.toEvidence().associateBy { it.name }
    assertEquals(EvidenceRecord("features", "kotlin", "2.1.20", ""), records["kotlin"])
    assertEquals("1.8.0", records["compose"]?.value)
    assertTrue("agp" !in records)
    assertEquals("", facts.copy(kotlin = KotlinBuildMetadata()).toEvidence().single { it.name == "kotlin" }.value)
  }

  @Test
  fun nativeAndComponentQueriesNeedNoDetailBindings() = runBlocking {
    val native = service.analyzeApp(context.packageName, category = "native")
    assertTrue(native.evidence.all { it.category == "native" })
    val services = service.analyzeApp(context.packageName, category = "services")
    assertTrue(services.evidence.isNotEmpty())
    assertTrue(services.evidence.all { it.category == "services" })
  }

  @Test
  fun appQueryFiltersAndPagesBeforeConstructingRecords() = runBlocking {
    val page = service.findApps(query = "target", offset = 1, limit = 1)
    assertEquals(2, page.total)
    assertEquals(listOf("test.c"), page.apps.map { it.packageName })
    assertEquals(listOf("test.c"), constructedPackages)
    assertEquals(-1, page.nextOffset)
    constructedPackages.clear()
    assertTrue(service.findApps(query = "target", offset = 2, limit = 1).apps.isEmpty())
    assertTrue(constructedPackages.isEmpty())
  }

  @Test
  fun featureFilterPagesOnlyConfirmedMatchesWithoutReadingUnrelatedMetadata() = runBlocking {
    inventory = listOf("z", "b", "a", "c").map { suffix ->
      packageInfo("test.$suffix", "Target $suffix").apply {
        if (suffix != "a") applicationInfo!!.splitSourceDirs = arrayOf("split.apk")
      }
    }
    val page = service.findApps(feature = "split_apks", offset = 1, limit = 1)
    assertEquals(3, page.total)
    assertEquals(2, page.nextOffset)
    assertEquals(listOf("test.c"), page.apps.map { it.packageName })
    assertEquals(listOf("split_apks"), page.apps.single().matches)
    assertEquals(listOf("test.c"), constructedPackages)
    assertTrue(page.warnings.isEmpty())
    assertTrue(service.findApps(feature = "split_apks", offset = Int.MAX_VALUE).apps.isEmpty())
    assertTrue(metadataReads.isEmpty())
    val unknown = service.findApps(feature = "agp", limit = 1)
    assertEquals(0, unknown.total)
    assertEquals(-1, unknown.nextOffset)
    assertEquals(4, unknown.warnings.size)
    assertTrue(metadataReads.isEmpty())
    assertEquals(listOf("test.c"), constructedPackages)
    assertEquals(null, featureUpdate)
  }

  @Test
  fun metadataFiltersExcludeArchivedPackagesAndReportIncompleteReads() = runBlocking {
    val archived = object : PackageInfo() {
      override fun getArchiveTimeMillis() = 1L
    }.apply {
      packageName = "test.archived"
      applicationInfo = ApplicationInfo().apply { nonLocalizedLabel = "Target archive" }
    }
    inventory = packages + archived
    for (feature in listOf("pwa", "xposed")) {
      metadataReads.clear()
      val page = service.findApps(query = "target", feature = feature, limit = 1)
      assertEquals(listOf("test.b", "test.c"), metadataReads)
      assertEquals(2, page.total)
      assertEquals(1, page.nextOffset)
      assertEquals("test.b", page.apps.single().packageName)
      assertTrue(page.warnings.single().contains("test.archived"))
    }
    assertEquals(null, featureUpdate)
  }

  @Test
  fun metadataFromAnotherInstallationCannotMatchTheEnumeratedRow() = runBlocking {
    for (feature in listOf("pwa", "xposed")) {
      inventory = listOf("updated", "reinstalled", "frozen").map { suffix ->
        packageInfo("test.$suffix", "Target $suffix").apply {
          longVersionCode = 1
          firstInstallTime = 10
          lastUpdateTime = 20
        }
      }
      nextInventory = inventory.map { item ->
        packageInfo(item.packageName, "Target").apply {
          longVersionCode = if (packageName == "test.updated") 2 else 1
          firstInstallTime = if (packageName == "test.reinstalled") 15 else 10
          lastUpdateTime = 20
          if (packageName == "test.frozen") applicationInfo!!.enabled = false
        }
      }
      val page = service.findApps(feature = feature, limit = 1)
      assertEquals(listOf("test.frozen"), page.apps.map { it.packageName })
      assertEquals(1, page.total)
      assertEquals(-1, page.nextOffset)
      assertEquals(listOf("test.reinstalled", "test.updated"), page.warnings.map { it.substringBefore(':') })
    }
  }

  @Test
  fun libraryQueryFiltersAndPagesBeforeConstructingRecords() = runBlocking {
    val page = service.findAppsUsingLibrary("android.permission.CAMERA", "permissions", offset = 1, limit = 1)
    assertEquals(2, page.total)
    assertEquals(listOf("test.c"), page.apps.map { it.packageName })
    assertEquals(listOf("test.c"), constructedPackages)
    assertEquals(-1, page.nextOffset)
  }

  @Test
  fun libraryQueryUsesOneInventoryWhenPackagesChangeDuringScan() = runBlocking {
    val permission = "android.permission.CAMERA"
    nextInventory = packages.filterNot { it.packageName == "test.b" } + packageInfo("test.new", "Target new")

    val first = service.findAppsUsingLibrary(permission, "permissions", includeSystem = true, limit = 2)
    assertEquals(listOf(true), inventoryReads)
    assertEquals(listOf("test.a", "test.c"), first.apps.map { it.packageName })
    assertEquals(2, first.total)
    assertEquals(-1, first.nextOffset)

    val second = service.findAppsUsingLibrary(permission, "permissions", offset = 1, limit = 1)
    assertEquals(listOf("test.new"), second.apps.map { it.packageName })
    assertEquals(2, second.total)
    assertTrue(service.findAppsUsingLibrary(permission, "permissions", offset = 2).apps.isEmpty())
    assertEquals(listOf(true, true, true), inventoryReads)
  }

  @Test
  fun snapshotPagesPreserveEmptyNodesTotalsAndNextOffset() = runBlocking {
    val dao = database.lcDao()
    dao.insert(TimeStampItem(3L, null, null))
    dao.insert(snapshot(2L).copy(packageName = "second.app"))
    dao.insert(snapshot(4L)) // An orphan row has no public snapshot identifier.
    assertEquals(SnapshotPage(listOf(SnapshotRecord(3, 0), SnapshotRecord(2, 2)), 3, 2), service.listSnapshots(limit = 2))
    assertEquals(SnapshotPage(listOf(SnapshotRecord(1, 1)), 3, -1), service.listSnapshots(offset = 2, limit = 2))
    assertEquals(SnapshotPage(emptyList(), 3, -1), service.listSnapshots(offset = Int.MAX_VALUE))
    for (timestamp in listOf(3L, 4L)) {
      assertThrows(AppFunctionElementNotFoundException::class.java) {
        runBlocking { service.compareSnapshot(timestamp) }
      }
    }
    dao.retainLatest(0, keep = null)
    assertEquals(SnapshotPage(emptyList(), 0, -1), service.listSnapshots())
  }

  @Test
  fun historicalComparisonRejectsBaselineDeletedAfterValidation() {
    disappearOnRead = 1L
    assertThrows(AppFunctionElementNotFoundException::class.java) {
      runBlocking { service.compareSnapshot(1L, 2L) }
    }
  }

  @Test
  fun historicalComparisonRejectsTargetDeletedAfterValidation() {
    disappearOnRead = 2L
    assertThrows(AppFunctionElementNotFoundException::class.java) {
      runBlocking { service.compareSnapshot(1L, 2L) }
    }
  }

  @Test
  fun currentComparisonRejectsBaselineDeletedAfterValidation() {
    disappearOnRead = 1L
    assertThrows(AppFunctionElementNotFoundException::class.java) {
      runBlocking { service.compareSnapshot(1L) }
    }
  }

  @Test
  fun currentComparisonRejectsRowsRemovedBeforeTimestampDeletion() {
    disappearOnRead = 1L
    keepTimestamp = true
    assertThrows(AppFunctionElementNotFoundException::class.java) {
      runBlocking { service.compareSnapshot(1L) }
    }
  }

  @Test
  fun incompleteActivitiesAreReportedWithoutInventingChanges() = runBlocking {
    val row = snapshot(1L)
    liveRows = mapOf(row.packageName to SnapshotRead(row, activitiesComplete = false))
    val uncertain = service.compareSnapshot(1L, packageName = row.packageName).changes.single()
    assertTrue(uncertain.activitiesIncomplete)
    assertTrue(uncertain.comparisonIncomplete)
    assertEquals(0, uncertain.added + uncertain.removed + uncertain.changed + uncertain.moved)
    assertEquals(0, uncertain.detailCount)
    assertTrue(uncertain.details.isEmpty())
    liveRows = mapOf(row.packageName to SnapshotRead(row))
    assertEquals(0, service.compareSnapshot(1L, packageName = row.packageName).total)
  }

  @Test
  fun unreadableHistoricalFieldsAreExcludedFromCountsAndExactDetails() = runBlocking {
    val dao = database.lcDao()
    val name = snapshot(1).packageName
    dao.update(requireNotNull(dao.getSnapshot(1, name)).copy(permissions = "", nativeLibs = "null"))
    dao.update(requireNotNull(dao.getSnapshot(2, name)).copy(versionCode = 2, permissions = "[\"camera\"]", services = "[\"known.Service\"]"))
    val forward = service.compareSnapshot(1, 2, packageName = name).changes.single()
    dao.insert(TimeStampItem(3, null, null))
    dao.insert(snapshot(3).copy(permissions = "", nativeLibs = "null"))
    val backward = service.compareSnapshot(2, 3, packageName = name).changes.single()
    assertEquals(1, forward.added)
    assertEquals(1, backward.removed)
    for (entry in listOf(forward, backward)) {
      assertTrue(entry.comparisonIncomplete && !entry.activitiesIncomplete)
      assertEquals(1, entry.added + entry.removed + entry.changed + entry.moved)
      assertEquals(1, entry.detailCount)
      assertEquals("known.Service", entry.details.single().name)
    }
  }

  @Test
  fun oneSidedMalformedDataAndUnavailableStatsSurviveListAndExactReports() = runBlocking {
    val dao = database.lcDao()
    dao.insert(snapshot(1).copy(packageName = "removed.app", services = "[null]"))
    dao.insert(snapshot(2).copy(packageName = "added.app", activities = "[null]"))
    val name = snapshot(1).packageName
    dao.update(
      requireNotNull(dao.getSnapshot(2, name)).copy(
        versionCode = 2,
        statsVersion = SnapshotItem.CURRENT_STATS_VERSION,
        dexStatsAvailable = false,
        resourceStatsAvailable = true,
        providers = "[\"example.Provider\"]"
      )
    )
    val summary = service.compareSnapshot(1, 2).changes
    assertEquals(3, summary.size)
    assertTrue(summary.all { it.comparisonIncomplete })
    for (row in summary) {
      val exact = service.compareSnapshot(1, 2, packageName = row.packageName).changes.single()
      assertTrue(exact.comparisonIncomplete)
      assertEquals(row.packageName == "added.app", exact.activitiesIncomplete)
      assertEquals(if (row.packageName == name) 1 else 0, exact.detailCount)
      assertEquals(exact.detailCount, row.added + row.removed + row.changed + row.moved)
      assertEquals(exact.detailCount, exact.details.size)
      if (row.packageName == name) assertEquals("example.Provider", exact.details.single().name)
    }
  }

  @Test
  fun exactLiveComparisonScansOneCandidateAndDoesNotPruneUnrelatedCache() = runBlocking {
    val dao = database.lcDao()
    val snapshot = snapshot(1L)
    val target = "added.0100"
    liveRows = (0 until 1000).associate { index ->
      val name = "added." + index.toString().padStart(4, '0')
      name to SnapshotRead(snapshot.copy(packageName = name))
    }
    val overview = service.compareSnapshot(1L, offset = 100, limit = 1)
    assertEquals(1001, overview.total)
    val fullReads = scanned.size
    assertEquals(1000, fullReads)
    scanned.clear()
    val unrelated = SnapshotDiffStoringItem("unrelated", 1L, false, "{}")
    dao.insertSnapshotDiffs(listOf(unrelated))
    val exact = service.compareSnapshot(1L, packageName = target)
    assertEquals(1, exact.total)
    assertEquals(overview.changes.single().packageName, exact.changes.single().packageName)
    assertEquals("added", exact.changes.single().change)
    assertEquals(listOf(target), scanned.toList())
    assertEquals(unrelated, dao.getSnapshotDiff(unrelated.packageName))
    assertEquals("removed", service.compareSnapshot(1L, packageName = snapshot.packageName).changes.single().change)
    assertEquals(0, service.compareSnapshot(1L, packageName = "absent").total)
    assertEquals(listOf(target), scanned.toList())
    InstrumentationRegistry.getInstrumentation().sendStatus(
      0,
      Bundle().apply { putString("stream", "Snapshot factory calls: overview=$fullReads exact=${scanned.size}\n") }
    )
  }

  @Test
  fun exactHistoricalComparisonPreservesPairingAndMissingPackageSemantics() = runBlocking {
    val dao = database.lcDao()
    for (i in 1..8) {
      val before = snapshot(1).copy(packageName = "pair.$i")
      dao.insert(before)
      dao.insert(before.copy(timeStamp = 2, versionCode = 2, versionName = "2"))
    }
    val all = service.compareSnapshot(1L, 2L)
    assertEquals(8, all.total)
    val exact = service.compareSnapshot(1L, 2L, "pair.3")
    assertEquals(1, exact.total)
    assertEquals(all.changes.single { it.packageName == "pair.3" }.newVersion, exact.changes.single().newVersion)
    val rows = checkNotNull(LocalSnapshotRepository(dao).getComparisonCandidates(1, 2, "pair.3"))
    assertEquals("pair.3", rows.left.single().packageName)
    assertEquals("pair.3", rows.right.single().packageName)
    for (key in listOf("missing", "test.app")) {
      assertEquals(0, service.compareSnapshot(1L, 2L, key).total)
    }
    val skipped = service.compareSnapshot(1L, 2L, "pair.3", offset = 1)
    assertEquals(1, skipped.total)
    assertTrue(skipped.changes.isEmpty())
  }

  @Test
  fun unchangedSnapshotsReturnSuccessfulEmptyComparison() = runBlocking {
    val page = service.compareSnapshot(1L, 2L)
    assertTrue(page.changes.isEmpty())
    assertEquals(0, page.total)
    assertEquals(-1, page.nextOffset)
  }

  @Test
  fun comparisonCancellationIsNotReportedAsMissingSnapshot() {
    cancelComparison = true
    assertThrows(CancellationException::class.java) {
      runBlocking { service.compareSnapshot(1L, 2L) }
    }
  }

  private class TestService(context: Context, private val koin: Koin) :
    BaseAppFunctionService(),
    KoinComponent {
    init {
      attachBaseContext(context)
    }

    override fun getKoin(): Koin = koin

    override fun resolveInventory(): AppFunctionInventory = error("Test calls entry points directly")

    override fun onExecuteFunction(
      request: ExecuteAppFunctionRequest,
      metadata: AppFunctionMetadata,
      cancellationSignal: CancellationSignal,
      callback: Consumer<ExecuteAppFunctionResponse>
    ) = error("Test calls entry points directly")
  }

  private fun packageInfo(name: String, label: String, system: Boolean = false) = PackageInfo().apply {
    packageName = name
    applicationInfo = ApplicationInfo().apply {
      packageName = name
      nonLocalizedLabel = label
      flags = if (system) ApplicationInfo.FLAG_SYSTEM else 0
    }
    requestedPermissions = if (label.startsWith("Target")) arrayOf("android.permission.CAMERA") else emptyArray()
  }

  private fun snapshot(timestamp: Long) = SnapshotItem(
    id = null, packageName = "test.app", timeStamp = timestamp, label = "Test", versionName = "1",
    versionCode = 1, isArchived = false, installedTime = 1, lastUpdatedTime = 1, isSystem = false,
    abi = 0, targetApi = 36, nativeLibs = "[]", services = "[]", activities = "[]", receivers = "[]",
    providers = "[]", permissions = "[]", metadata = "[]", packageSize = 1, compileSdk = 36, minSdk = 24
  )

  private inline fun <reified T> fake(crossinline invoke: (String, Array<out Any?>) -> Any?): T {
    return Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
      invoke(method.name, args.orEmpty())
    } as T
  }
}
