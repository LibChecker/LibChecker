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
import com.absinthe.libchecker.database.entity.FeatureUpdate
import com.absinthe.libchecker.database.entity.Features
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinBuildMetadata
import com.absinthe.libchecker.domain.app.feature.PackageFeatureEvidence
import com.absinthe.libchecker.domain.app.list.AppListItemFactory
import com.absinthe.libchecker.domain.app.repository.AppListRepository
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.rules.CloudRulesRepository
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.domain.snapshot.SnapshotHistoryReader
import com.absinthe.libchecker.domain.snapshot.SnapshotItemFactory
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonLists
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotDiffsUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotItemsUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotListsUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotWithInstalledAppsUseCase
import com.absinthe.libchecker.domain.snapshot.track.usecase.CompareTrackedSnapshotListsUseCase
import com.absinthe.libchecker.domain.statistics.reference.usecase.ComputeLibReferenceUseCase
import java.lang.reflect.Proxy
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
import org.koin.dsl.koinApplication
import org.koin.dsl.module

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 36)
class AppFunctionQueriesTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private lateinit var container: KoinApplication
  private lateinit var service: TestService
  private val constructedPackages = mutableListOf<String>()
  private var featureUpdate: FeatureUpdate? = null
  private lateinit var database: LCDatabase
  private var disappearOnRead: Long? = null
  private var keepTimestamp = false
  private var cancelComparison = false

  private val packages = listOf(
    packageInfo("test.z", "Other"),
    packageInfo("test.a", "Target system", system = true),
    packageInfo("test.c", "Target C"),
    packageInfo("test.b", "Target B")
  )
  private var inventory = packages
  private var nextInventory: List<PackageInfo>? = null
  private val inventoryReads = mutableListOf<Boolean>()

  @Before
  fun setUp() {
    val revision = MutableStateFlow(0L)
    val installed = fake<InstalledAppRepository> { method, args ->
      when (method) {
        "getApplicationRevision" -> revision

        "getApplicationList" -> {
          inventoryReads.add(args[0] as Boolean)
          val captured = inventory
          inventory = nextInventory ?: captured
          captured
        }

        "getInstalledPackages" -> inventory

        "getPackageInfo" -> {
          val flags = args[1] as Int
          if (flags == PackageManager.GET_PERMISSIONS) {
            return@fake inventory.firstOrNull { it.packageName == args[0] }
          }
          context.packageManager.getPackageInfo(context.packageName, flags).apply {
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

        "getInstallSource" -> null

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

      override suspend fun getComparisonCandidates(oldTimestamp: Long, newTimestamp: Long): SnapshotComparisonLists? {
        beforeRead(oldTimestamp)
        beforeRead(newTimestamp)
        return local.getComparisonCandidates(oldTimestamp, newTimestamp)
      }

      override suspend fun getComparisonKeys(timestamp: Long) = run {
        beforeRead(timestamp)
        local.getComparisonKeys(timestamp)
      }
    }
    val compareItems = CompareSnapshotItemsUseCase()
    val compare = CompareSnapshotDiffsUseCase(
      snapshots,
      CompareTrackedSnapshotListsUseCase(snapshots, CompareSnapshotListsUseCase(compareItems)),
      CompareSnapshotWithInstalledAppsUseCase(
        context.packageManager,
        installed,
        fake<SnapshotItemFactory> { _, _ -> error("Current comparison should stop at the missing baseline") },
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
    val update = checkNotNull(featureUpdate)
    assertEquals(context.packageName, update.packageName)
    assertEquals(expectedBits, update.storedFlags and expectedBits)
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
