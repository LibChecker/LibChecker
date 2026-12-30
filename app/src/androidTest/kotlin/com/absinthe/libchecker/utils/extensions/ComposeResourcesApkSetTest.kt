package com.absinthe.libchecker.utils.extensions

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.toBitmap
import androidx.core.view.descendants
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.ACTION
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.appfunctions.toEvidence
import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.constant.Constants.ARMV8
import com.absinthe.libchecker.constant.Constants.ARMV8_STRING
import com.absinthe.libchecker.constant.options.AdvancedOptions
import com.absinthe.libchecker.constant.options.LibReferenceOptions
import com.absinthe.libchecker.data.statistics.AndroidKotlinVersionRepository
import com.absinthe.libchecker.data.statistics.AndroidStatisticEvidenceRepository
import com.absinthe.libchecker.database.RulesRepository
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.app.buildmetadata.ComposeResourcesDetector.usesComposeMultiplatformResources
import com.absinthe.libchecker.domain.app.detail.abi.AppDetailAbi
import com.absinthe.libchecker.domain.app.detail.action.DetailAppInfoResolver
import com.absinthe.libchecker.domain.app.detail.action.DetailItemResolver
import com.absinthe.libchecker.domain.app.detail.content.DetailContentResolver
import com.absinthe.libchecker.domain.app.detail.feature.GetAppDetailFeaturesUseCase
import com.absinthe.libchecker.domain.app.detail.feature.archiveLauncherIconIds
import com.absinthe.libchecker.domain.app.detail.model.EXPORTED
import com.absinthe.libchecker.domain.app.detail.model.LibStringComponentItemDisplay
import com.absinthe.libchecker.domain.app.detail.model.LibStringItem
import com.absinthe.libchecker.domain.app.detail.model.LibStringItemNameDisplay.Decoration
import com.absinthe.libchecker.domain.app.detail.packageinfo.GetAppDetailPackageSizeUseCase
import com.absinthe.libchecker.domain.app.detail.presentation.DetailAnalysisTarget
import com.absinthe.libchecker.domain.app.detail.presentation.DetailFeatureState
import com.absinthe.libchecker.domain.app.detail.presentation.DetailPackageState
import com.absinthe.libchecker.domain.app.detail.presentation.DetailPresentationLoader
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.domain.app.detail.presentation.content.DetailContentLoader
import com.absinthe.libchecker.domain.app.detail.ui.ApkDetailActivity
import com.absinthe.libchecker.domain.app.feature.CURRENT_FEATURE_SCAN
import com.absinthe.libchecker.domain.app.feature.FeatureUpdate
import com.absinthe.libchecker.domain.app.feature.Features
import com.absinthe.libchecker.domain.app.feature.PackageFeatureDetector.scanFeatures
import com.absinthe.libchecker.domain.app.feature.readPackageFeatures
import com.absinthe.libchecker.domain.app.list.export.ExportIssues
import com.absinthe.libchecker.domain.app.list.export.parseIntentActions
import com.absinthe.libchecker.domain.app.list.export.readExportBuildFeatures
import com.absinthe.libchecker.domain.app.packageinfo.GetArchivePackageInfoUseCase
import com.absinthe.libchecker.domain.app.packageinfo.PrepareApkAnalysisPackageUseCase
import com.absinthe.libchecker.domain.app.packageinfo.deleteApkAnalysisCache
import com.absinthe.libchecker.domain.app.repository.AppListRepository
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.snapshot.comparison.archive.BuildArchiveSnapshotItemUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.presentation.SnapshotComparisonWorkflow
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.BuildPackageComparisonSnapshotItemUseCase
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticDexClassQuery
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticManifestAttributeQuery
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticManifestElement
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticStringOperator
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticStringPattern
import com.absinthe.libchecker.domain.statistics.chart.repository.StatisticArtifactQuery
import com.absinthe.libchecker.domain.statistics.chart.repository.StatisticEvidenceRepository
import com.absinthe.libchecker.domain.statistics.reference.usecase.ComputeLibReferenceUseCase
import com.absinthe.libchecker.domain.statistics.reference.usecase.GetLibReferenceAppsUseCase
import com.absinthe.libchecker.fixtures.XmlFixture
import com.absinthe.libchecker.fixtures.XmlTag
import com.absinthe.libchecker.fixtures.XmlValue
import com.absinthe.libchecker.fixtures.classDex
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.uuid.Uuid
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.koin.core.context.GlobalContext

@SdkSuppress(minSdkVersion = 31)
class ComposeResourcesApkSetTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val directory = File("/data/local/tmp/lc-cmp-${Uuid.random()}")
  private val packageName = "com.example.cmp"

  @Before
  fun setUp() {
    shell("mkdir -m 777 ${directory.path}")
  }

  @After
  fun tearDown() {
    shell("rm -rf ${directory.path}")
  }

  @Test
  fun archivePermissionsAndLibrariesNeverComeFromAnInstallationWithTheSameName() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val installed = GlobalContext.get().get<InstalledAppRepository>()
    var lookups = 0
    val counted = object : InstalledAppRepository by installed {
      override fun getPackageInfo(packageName: String, flags: Int, resolveFrozenArchiveInfo: Boolean): PackageInfo {
        lookups++
        return PackageInfo().apply {
          this.packageName = packageName
          requestedPermissions = arrayOf("installed.only")
          requestedPermissionsFlags = intArrayOf(0)
        }
      }
    }
    val file = write("archive.apk", apk(context.packageName, extraEntries = mapOf("lib/arm64-v8a/libarchive.so" to "archive")))
    val extracted = write("libinstalled.so", byteArrayOf(1))
    val archive = PackageInfo().apply {
      packageName = context.packageName
      requestedPermissions = arrayOf("archive.only", "implicit")
      requestedPermissionsFlags = intArrayOf(0, PackageInfo.REQUESTED_PERMISSION_IMPLICIT)
      applicationInfo = ApplicationInfo().apply {
        sourceDir = file.path
        nativeLibraryDir = extracted.parent
      }
    }
    val repository = AndroidStatisticEvidenceRepository(context.packageManager, counted)
    val expected = mapOf(
      StatisticArtifactQuery.RequestedPermissions(listOf("installed.only")) to false,
      StatisticArtifactQuery.RequestedPermissions(listOf("archive.only")) to true,
      StatisticArtifactQuery.RequestedPermissions(listOf("implicit")) to false,
      StatisticArtifactQuery.NativeLibrary("libarchive.so") to true,
      StatisticArtifactQuery.NativeLibrary("libinstalled.so") to false
    )
    assertEquals(expected, repository.matchesAll(AnalysisSource.Archive(archive), expected.keys))
    assertEquals(0, lookups)
    val row = LCItem(archive.packageName, "app", "1", 0, 0, 0, false, 0, 0, 35, 0)
    val installedPermission = StatisticArtifactQuery.RequestedPermissions(listOf("installed.only"))
    assertEquals(true, repository.matchesAll(row, setOf(installedPermission))[installedPermission])
    assertEquals(1, lookups)
  }

  private fun XmlTag.declare(ns: String, tag: String, vararg actions: String) {
    child(null, tag).apply {
      attr(ns, "name", android.R.attr.name, null, XmlValue.text(".Shared"))
      attr(ns, "exported", android.R.attr.exported, null, XmlValue(TypedValue.TYPE_INT_BOOLEAN, -1))
      child(null, "intent-filter").apply {
        for (action in actions) {
          child(null, "action").apply {
            attr(ns, "name", android.R.attr.name, action, XmlValue.text(action))
          }
        }
      }
    }
  }

  @Test
  fun archiveEntryMergesSplitComponentsByType() = runBlocking {
    val base = apk(packageName) { launcherActivity(it, ".Shared") }
    val feature = apk(packageName, "config.resources", provider = true) {
      declare(it, "activity", "open-feature")
      declare(it, "receiver", "broadcast")
      declare(it, "service", "bind")
    }
    val undeclared = apk(packageName, "other") { declare(it, "receiver", "undeclared") }
    val detail = GlobalContext.get().get<DetailContentResolver>()
    for (xapk in listOf(false, true)) {
      val file = writeArchive(xapk, feature, base, undeclared = undeclared)
      val archive = checkNotNull(GetArchivePackageInfoUseCase().read(file)) { "Failed to open ${file.name}" }
      val info = archive.packageInfo
      val name = "$packageName.Shared"
      assertEquals(listOf(name), info.activities.orEmpty().map { it.name })
      assertEquals(listOf(name), info.receivers.orEmpty().map { it.name })
      assertEquals(listOf(name), info.services.orEmpty().map { it.name })
      assertEquals("$packageName.resources", info.providers.orEmpty().single().authority)
      val result = detail.readComponents(archive.source, null, archive.unresolvedFlags, null)
      assertTrue(result.complete)
      assertEquals(1, result.receivers.orEmpty().size)
      assertEquals(setOf(Intent.ACTION_MAIN, "open-feature"), result.actionsByComponent[ACTIVITY to name])
      assertEquals(setOf("broadcast"), result.actionsByComponent[RECEIVER to name])
      val unknown = StatisticArtifactQuery.ManifestReceiverActions(listOf("undeclared"))
      assertEquals(false, GlobalContext.get().get<StatisticEvidenceRepository>().matchesAll(archive.source, setOf(unknown))[unknown])
      val reused = archive.source.resolveApks({}) { throw AssertionError("Repeated identity read: $it") }
      assertEquals(2, reused.files.size)
    }
  }

  @Test
  fun archiveHeaderUsesOnlyValidatedSplits() = runBlocking {
    val loader = GlobalContext.get().get<DetailPresentationLoader>()
    val base = apk(packageName)
    val libs = mapOf("lib/arm64-v8a/libfeature.so" to "feature")
    for (owner in listOf(packageName, "foreign.app")) {
      val info = archive(false, apk(owner, "feature", extraEntries = libs), base)
      val features = DetailFeatureState()
      coroutineScope { loader.initAbiInfo(this, features, info, true) }
      val abi = checkNotNull(features.abiBundleStateFlow.value)
      assertEquals(owner == packageName, ARMV8 in abi.abiSet)
      assertEquals(1, info.applicationInfo!!.splitSourceDirs!!.size)
    }
  }

  @Test
  fun archiveComparisonUsesOnlyValidatedSplits() = runBlocking {
    val compare = GlobalContext.get().get<BuildArchiveSnapshotItemUseCase>()
    val cache = instrumentation.targetContext.cacheDir
    val base = apk(packageName)
    for (xapk in listOf(false, true)) {
      for (owner in listOf(packageName, "foreign.app")) {
        val split = flutterSplit(owner)
        val file = writeArchive(xapk, split, base)
        val snapshot = checkNotNull(compare(Uri.fromFile(file), cache, 48) { error("Insufficient space") }).snapshotItem
        assertEquals(owner == packageName, snapshot.dexInfo.contains("classes.dex"))
        assertEquals(base.size.toLong() + if (owner == packageName) split.size else 0, snapshot.packageSize)
        if (owner == packageName) assertTrue(snapshot.dexInfo.contains("feature"))
      }
    }

    // A rejected member must not shadow an accepted one with the same manifest split name.
    val feature = flutterSplit(packageName)
    val manifest = """
      {
        "xapk_version": 2, "package_name": "$packageName", "name": "CMP fixture",
        "version_code": 1, "version_name": "1", "split_configs": ["a", "b"],
        "split_apks": [
          {"file": "$packageName.apk", "id": "base"},
          {"file": "a.apk", "id": "a"},
          {"file": "b.apk", "id": "b"}
        ]
      }
    """.trimIndent().toByteArray()
    val file = write(
      "shadowed.xapk",
      zip(mapOf("manifest.json" to manifest, "$packageName.apk" to base, "a.apk" to feature, "b.apk" to flutterSplit("foreign.app")))
    )
    val snapshot = checkNotNull(compare(Uri.fromFile(file), cache, 48) { error("Insufficient space") }).snapshotItem
    assertEquals(base.size.toLong() + feature.size, snapshot.packageSize)
    assertTrue(snapshot.dexInfo.contains("feature"))
    assertTrue(snapshot.hasDexStats() && snapshot.hasResourceStats())

    val unreadable = writeArchive(true, byteArrayOf(1, 2, 3), base)
    val incomplete = checkNotNull(compare(Uri.fromFile(unreadable), cache, 48) { error("Insufficient space") }).snapshotItem
    assertFalse(incomplete.hasDexStats())
    assertFalse(incomplete.hasResourceStats())
  }

  @Test
  fun invalidArchiveMembersContributeNeitherComponentsNorNativeOrDexEvidence() = runBlocking {
    val descriptor = "Lsample/Rejected;"
    val dex = classDex(descriptor)
    val entries = mapOf("lib/arm64-v8a/librejected.so" to "rejected")
    val queries = setOf(
      StatisticArtifactQuery.ManifestReceiverActions(listOf("rejected")),
      StatisticArtifactQuery.ArchiveEntries(entries.keys.toList()),
      StatisticArtifactQuery.NativeLibrary("librejected.so"),
      StatisticArtifactQuery.DexClasses(listOf(StatisticDexClassQuery(name = StatisticStringPattern(StatisticStringOperator.EQUAL, descriptor))))
    )
    val koin = GlobalContext.get()
    val detail = koin.get<DetailContentResolver>()
    val dexReads = mutableListOf<File>()
    val statistics = AndroidStatisticEvidenceRepository(instrumentation.targetContext.packageManager, koin.get()) {
      dexReads += it
      ZipFileCompat(it)
    }
    for (xapk in listOf(false, true)) {
      for ((owner, version) in listOf("foreign.app" to 1, packageName to 2)) {
        val split = apk(owner, "config.resources", version, provider = true, extraEntries = entries, dex = dex) {
          declare(it, "receiver", "rejected")
        }
        val info = archive(xapk, split, base = apk(packageName))
        assertTrue(info.receivers.isNullOrEmpty())
        assertTrue(info.providers.isNullOrEmpty())
        val source = AnalysisSource.Archive(info)
        val components = detail.readComponents(source, null, emptyMap(), null)
        assertFalse(components.complete)
        assertTrue(components.actionsByComponent.isEmpty())
        assertTrue(detail.getNativeLibraries(source, null, ARMV8).itemsByAbi.values.flatten().isEmpty())
        dexReads.clear()
        assertTrue(statistics.matchesAll(source, queries).isEmpty())
        assertEquals(listOf(File(info.applicationInfo!!.sourceDir)), dexReads)
      }
    }
  }

  @Test
  fun splitActionsRejectInvalidAndUnknownMembers() = runBlocking {
    val info = packageInfo(write("base.apk", apk(packageName)))
    fun member(name: String, split: String, owner: String = packageName, version: Int = 1) = write(name, apk(owner, split, version) { declare(it, "receiver", name) }).path
    member("split_ignored.apk", "undeclared")
    info.applicationInfo!!.splitSourceDirs = arrayOf(
      member("a.apk", "feature"),
      member("b.apk", "feature"),
      member("foreign.apk", "other", "org.other"),
      member("old.apk", "old", version = 2)
    )
    val source = AnalysisSource.Archive(info)
    val detail = GlobalContext.get().get<DetailContentResolver>().readComponents(source, null, emptyMap(), null)
    assertEquals(mapOf((RECEIVER to "$packageName.Shared") to setOf("a.apk")), detail.actionsByComponent)
    assertFalse(detail.complete)
    val valid = StatisticArtifactQuery.ManifestReceiverActions(listOf("a.apk"))
    val invalid = StatisticArtifactQuery.ManifestReceiverActions(listOf("b.apk", "old.apk", "foreign.apk", "split_ignored.apk"))
    val statistics = GlobalContext.get().get<StatisticEvidenceRepository>()
    assertEquals(mapOf(valid to true), statistics.matchesAll(source, setOf(valid, invalid)))
    val issues = ExportIssues()
    assertEquals(listOf("a.apk"), parseIntentActions(info, issues)[RECEIVER to "$packageName.Shared"])
    assertTrue("manifest" in issues.missing)
  }

  @Test
  fun declaredSplitActionsAgreeAcrossDetailExportStatisticsAndReferences() = runBlocking {
    val base = write("base.apk", apk(packageName) { declare(it, "activity", "z", "b") })
    val split = File(directory, "feature.apk")
    write("split_unrelated.apk", apk(packageName, "other") { declare(it, "receiver", "unrelated") })
    val info = PackageInfo().apply {
      packageName = this@ComposeResourcesApkSetTest.packageName
      applicationInfo = ApplicationInfo().apply {
        sourceDir = base.path
        splitSourceDirs = arrayOf(split.path, base.path, split.path)
      }
    }
    val source = AnalysisSource.Archive(info)
    val koin = GlobalContext.get()
    val detail = koin.get<DetailContentResolver>()
    val statistics = koin.get<StatisticEvidenceRepository>()
    val activity = ACTIVITY to "$packageName.Shared"
    val receiver = RECEIVER to "$packageName.Shared"
    val broadcast = StatisticArtifactQuery.ManifestReceiverActions(listOf("broadcast"))
    val other = StatisticArtifactQuery.ManifestReceiverActions(listOf("a", "unrelated"))
    val partial = detail.readComponents(source, null, emptyMap(), null)
    assertFalse(partial.complete)
    assertEquals(listOf("z", "b"), partial.actionsByComponent.getValue(activity).toList())
    assertNull(statistics.matchesAll(source, setOf(broadcast))[broadcast])
    val issues = ExportIssues()
    assertEquals(listOf("b", "z"), parseIntentActions(info, issues)[activity])
    assertEquals(setOf("manifest"), issues.missing)

    write(
      split.name,
      apk(packageName, "feature") {
        declare(it, "activity", "a", "z")
        declare(it, "receiver", "broadcast", "b")
      }
    )
    val recovered = detail.readComponents(source, null, emptyMap(), partial)
    assertTrue(recovered.complete)
    assertEquals(listOf(".Shared"), recovered.receivers.orEmpty().map { it.componentName })
    assertEquals(listOf("z", "b", "a"), recovered.actionsByComponent.getValue(activity).toList())
    assertEquals(listOf("broadcast", "b"), recovered.actionsByComponent.getValue(receiver).toList())
    assertEquals(mapOf(activity to listOf("a", "b", "z"), receiver to listOf("b", "broadcast")), parseIntentActions(info, ExportIssues()))
    assertEquals(mapOf(broadcast to true, other to false), statistics.matchesAll(source, setOf(broadcast, other)))

    val installed = object : InstalledAppRepository by koin.get<InstalledAppRepository>() {
      override fun getPackageInfo(packageName: String, flags: Int, resolveFrozenArchiveInfo: Boolean): PackageInfo {
        assertEquals(0, flags)
        assertFalse(resolveFrozenArchiveInfo)
        return info
      }
    }
    val config = ComputeLibReferenceUseCase.ReferenceConfig(true, LibReferenceOptions.ACTION)
    val index = checkNotNull(ComputeLibReferenceUseCase(installed, RulesRepository).buildIndex(config, listOf(info)) {})
    assertEquals(setOf("z", "b", "a", "broadcast"), index.snapshotReferences().map { it.name }.toSet())
    assertTrue(index.snapshotReferences().all { it.type == ACTION && it.packageNames == setOf(packageName) })
    val apps = GetLibReferenceAppsUseCase(installed, RulesRepository)
    val row = LCItem(packageName, "App", "1", info.getVersionCode(), 0, 0, false, 0, 0, 35, 0)
    for ((name, type) in listOf("broadcast" to RECEIVER, "b" to ACTIVITY)) {
      val result = apps(GetLibReferenceAppsUseCase.Request(listOf(row), name, ACTION, true))
      assertEquals(GetLibReferenceAppsUseCase.ActionTarget("$packageName.Shared", type), result.actionTargets[packageName])
    }
  }

  @Test
  fun unreadableManifestAttributesRemainUnknownUntilRepairedAtSameRevision() {
    val context = instrumentation.targetContext
    val repository = AndroidStatisticEvidenceRepository(context.packageManager, GlobalContext.get().get())
    val query = StatisticArtifactQuery.ManifestAttribute(
      StatisticManifestAttributeQuery(StatisticManifestElement.APPLICATION, "android:debuggable", true)
    )
    fun answer(file: File): Boolean? {
      val info = PackageInfo().apply {
        packageName = this@ComposeResourcesApkSetTest.packageName
        applicationInfo = ApplicationInfo().apply { sourceDir = file.path }
      }
      return repository.matchesAll(AnalysisSource.Archive(info), setOf(query))[query]
    }
    assertEquals(false, answer(write("absent.apk", apk(packageName))))
    assertNull(answer(write("missing-manifest.apk", zip(mapOf("assets/marker" to byteArrayOf(1))))))
    assertNull(answer(write("malformed.apk", zip(mapOf("AndroidManifest.xml" to byteArrayOf(1, 2, 3))))))
    val valid = apk(packageName) { ns ->
      attr(ns, "debuggable", android.R.attr.debuggable, null, XmlValue(TypedValue.TYPE_INT_BOOLEAN, -1))
    }
    val target = write("repair.apk", ByteArray(valid.size))
    shell("touch -t 202601020304.05 ${target.path}")
    val modified = target.lastModified()
    assertNull(answer(target))
    write(target.name, valid)
    shell("touch -t 202601020304.05 ${target.path}")
    assertEquals(modified, target.lastModified())
    assertEquals(true, answer(target))
  }

  @Test
  fun unreadableArchiveDoesNotTurnMissingEntriesIntoNegativeEvidence() {
    val repository = GlobalContext.get().get<StatisticEvidenceRepository>()
    val missing = File(directory, "unavailable.apk")
    val info = PackageInfo().apply {
      packageName = "com.example.test"
      applicationInfo = ApplicationInfo().apply { sourceDir = missing.path }
      requestedPermissions = arrayOf("com.example.PERMISSION")
    }
    val permission = StatisticArtifactQuery.RequestedPermissions(listOf("com.example.PERMISSION"))
    val queries = setOf(
      permission,
      StatisticArtifactQuery.ArchiveEntries(listOf("marker")),
      StatisticArtifactQuery.ManifestReceiverActions(listOf("action")),
      StatisticArtifactQuery.NativeLibrary("libmissing.so")
    )
    assertEquals(mapOf(permission to true), repository.matchesAll(AnalysisSource.Archive(info), queries))
  }

  @Test
  fun detailOnlyReusesFeatureBitsFromTheCurrentInstallation() = runBlocking {
    val owner = instrumentation.targetContext.packageName
    val file = write("base.apk", apk(owner, extraEntries = mapOf("META-INF/androidx.compose.ui_ui.version" to "1.0.0")))
    val info = packageInfo(file)
    val koin = GlobalContext.get()
    val current = LCItem(owner, owner, "1", info.longVersionCode, 12, 34, false, 0, CURRENT_FEATURE_SCAN, 35, 0)
    info.firstInstallTime = current.installedTime
    info.lastUpdateTime = current.lastUpdatedTime
    var row: LCItem? = current
    var writes = 0
    var reads = 0
    val repository = object : AppListRepository by koin.get<AppListRepository>() {
      override suspend fun getItem(packageName: String): LCItem? {
        reads++
        return row
      }

      override suspend fun updateFeatures(updates: List<FeatureUpdate>) {
        writes += updates.size
      }
    }
    val useCase = GetAppDetailFeaturesUseCase(repository, koin.get())
    assertFalse(useCase(info, isApk = false).features.any { it.featureType == Features.JETPACK_COMPOSE })
    assertEquals(0, writes)
    for (stale in listOf(current.copy(installedTime = 11), current.copy(lastUpdatedTime = 33), current.copy(versionCode = 0), null)) {
      row = stale
      assertTrue(useCase(info, isApk = false).features.any { it.featureType == Features.JETPACK_COMPOSE })
    }
    assertEquals(4, writes)
    row = current
    assertTrue(useCase(info, isApk = true).features.any { it.featureType == Features.JETPACK_COMPOSE })
    assertEquals(5, reads)
    assertEquals(4, writes)
  }

  @Test
  fun missingLabelAndIconStillExposeArchiveIdentity() {
    val file = write("minimal.apk", apk(packageName, version = 42))
    val info = requireNotNull(GetArchivePackageInfoUseCase()(file))
    val manager = instrumentation.targetContext.packageManager
    assertEquals(packageName, info.packageName)
    assertEquals(42L, info.longVersionCode)
    assertEquals(packageName, info.getAppName(manager))
    assertNotNull(requireNotNull(info.applicationInfo).loadIcon(manager))
  }

  @Test
  fun archiveWithoutAndroidManifestDoesNotMasqueradeAsAnApk() {
    val module = zip(
      mapOf(
        "module.json" to """{"app":{"bundleName":"example.module"},"module":{"name":"entry","type":"entry"}}""".toByteArray(),
        "ets/modules.abc" to byteArrayOf(0),
        "libs/arm64-v8a/libflutter.so" to byteArrayOf(1)
      )
    )
    assertNull(GetArchivePackageInfoUseCase()(write("entry.zip", module)))
  }

  @Test
  fun openingApksShowsSplitLibraryAndMatchedRule() = runBlocking {
    val expectedLabel = InstrumentationRegistry.getArguments().getString("expectedFlutterLabel", "Flutter")
    val context = instrumentation.targetContext
    val file = File.createTempFile("split-analysis-", ".apks", context.cacheDir)
    try {
      val split = apk(packageName, "config.resources", extraEntries = mapOf("lib/$ARMV8_STRING/libflutter.so" to "fixture"))
      file.writeBytes(zip(mapOf("base.apk" to apk(packageName), "split_config.resources.apk" to split)))
      val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
      val intent = Intent(Intent.ACTION_VIEW, uri, context, ApkDetailActivity::class.java)
        .setDataAndType(uri, "application/vnd.android.package-archive")
      ActivityScenario.launch<ApkDetailActivity>(intent).use { scenario ->
        var observed = ""
        val loaded = withTimeoutOrNull(20_000) {
          var matched = false
          while (!matched) {
            scenario.onActivity { activity ->
              val model = ViewModelProvider(activity)[DetailViewModel::class.java]
              val content = activity.findViewById<ViewGroup>(android.R.id.content)
              val labels = content.descendants.filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()
              observed = "${model.packageInfoStateFlow.value?.packageName} ${model.tabs.state.value} $labels"
              matched = model.isPackageInfoAvailable() && model.packageName() == packageName &&
                labels.any { "libflutter.so" in it } && labels.any { expectedLabel in it }
            }
            if (!matched) delay(50)
          }
          true
        }
        assertTrue(observed, loaded == true)
      }
    } finally {
      file.delete()
    }
  }

  @Test
  fun apksEvidenceCannotCrossPackageBoundaries() {
    assertArchivePackageIsolation(xapk = false)
  }

  @Test
  fun xapkEvidenceCannotCrossPackageBoundaries() {
    assertArchivePackageIsolation(xapk = true)
  }

  @Test
  fun childAttributesCannotOverrideSplitPackageIdentity() {
    val split = apk("com.example.unrelated", "config.resources", payload = true, applicationPackage = packageName)
    assertFalse(archive(false, split).usesComposeMultiplatformResources())
  }

  @Test
  fun splitOnlyEvidenceAgreesAcrossListArchiveDetailExportAndStatistics() = runBlocking {
    val koin = GlobalContext.get()
    val detail = koin.get<GetAppDetailFeaturesUseCase>()
    val entries = mapOf(
      "META-INF/androidx.compose.ui_ui.version" to "1.8.2",
      "kotlin-tooling-metadata.json" to """{"buildSystem":"Gradle","buildSystemVersion":"8.14","buildPlugin":"org.jetbrains.kotlin.gradle.plugin.KotlinAndroidPluginWrapper","buildPluginVersion":"2.3.20","projectTargets":[]}"""
    )
    for (xapk in listOf(false, true)) {
      val info = archive(xapk, apk(packageName, "config.resources", extraEntries = entries))
      val update = info.scanFeatures()
      assertTrue(update.complete)
      assertTrue(update.flags and Features.KOTLIN_USED != 0)
      assertTrue(update.flags and Features.JETPACK_COMPOSE != 0)
      val features = detail(info, -1, isApk = true).features.associateBy { it.featureType }
      assertEquals("2.3.20", features[Features.KOTLIN_USED]?.extras?.get("Kotlin"))
      assertEquals("1.8.2", features[Features.JETPACK_COMPOSE]?.version)
      val issues = ExportIssues()
      val export = readExportBuildFeatures(info, issues) { null }
      assertTrue(issues.missing.toString(), issues.missing.isEmpty())
      assertTrue(export.kotlinDetected && export.composeDetected)
      assertEquals("2.3.20", export.kotlinVersion)
      assertEquals("1.8.2", export.composeVersion)
      val installed = object : InstalledAppRepository by koin.get<InstalledAppRepository>() {
        override fun getPackageInfo(packageName: String, flags: Int, resolveFrozenArchiveInfo: Boolean) = info
      }
      val split = write("stats.apk", apk(packageName, "config.resources", extraEntries = entries))
      info.applicationInfo!!.splitSourceDirs = arrayOf(split.path)
      val statistics = AndroidKotlinVersionRepository(installed)
      assertEquals("2.3.20", statistics.getVersion(packageName))
      val modified = entries + mapOf(
        "kotlin-tooling-metadata.json" to entries.getValue("kotlin-tooling-metadata.json").replace("2.3.20", "2.3.123"),
        "assets/extra" to "changed split size"
      )
      write(split.name, apk(packageName, "config.resources", extraEntries = modified))
      assertEquals("2.3.123", statistics.getVersion(packageName))
    }
  }

  @Test
  fun mixedSplitsKeepValidEvidenceAndRejectForeignOrStaleMembers() = runBlocking {
    val compose = "META-INF/androidx.compose.ui_ui.version"
    val info = packageInfo(write("base.apk", apk(packageName)))
    val kotlin = mapOf("kotlin/kotlin.kotlin_builtins" to "")
    val valid = write("valid.apk", apk(packageName, "feature", extraEntries = mapOf(compose to "1.8")))
    info.applicationInfo!!.splitSourceDirs = arrayOf(
      valid.path,
      valid.path,
      write("earlier.apk", apk(packageName, "second", extraEntries = mapOf(compose to "1.6"))).path,
      write("foreign.apk", apk("org.other", "foreign", extraEntries = kotlin)).path,
      write("old.apk", apk(packageName, "old", version = 2, extraEntries = kotlin)).path,
      File(directory, "missing.apk").path
    )
    val composeEntry = StatisticArtifactQuery.ArchiveEntries(listOf(compose))
    val foreignEntry = StatisticArtifactQuery.ArchiveEntries(kotlin.keys.toList())
    val evidence = GlobalContext.get().get<StatisticEvidenceRepository>()
    assertEquals(
      // Valid members prove a hit, but unreadable or foreign members cannot prove absence.
      mapOf(composeEntry to true),
      evidence.matchesAll(AnalysisSource.Archive(info), setOf(composeEntry, foreignEntry))
    )
    val missingBase = PackageInfo().apply {
      packageName = info.packageName
      applicationInfo = ApplicationInfo().apply { splitSourceDirs = arrayOf(valid.path) }
    }
    assertNull(evidence.matchesAll(AnalysisSource.Archive(missingBase), setOf(composeEntry))[composeEntry])
    val update = info.scanFeatures()
    assertTrue(update.needsRetry)
    assertEquals(0, update.flags and Features.KOTLIN_USED)
    val issues = ExportIssues()
    val export = readExportBuildFeatures(info, issues) { null }
    assertTrue("split APK" in issues.missing)
    assertFalse(export.kotlinDetected)
    assertEquals("1.6", export.composeVersion)
    val detail = GlobalContext.get().get<GetAppDetailFeaturesUseCase>()(info, -1, isApk = true)
    assertFalse(detail.features.any { it.featureType == Features.KOTLIN_USED })
    assertEquals("1.6", detail.features.single { it.featureType == Features.JETPACK_COMPOSE }.version)
  }

  @Test
  fun standaloneArchiveIgnoresMatchingInstalledSiblings() = runBlocking {
    val info = packageInfo(write("base.apk", apk(packageName)))
    info.applicationInfo!!.enabled = false
    write("split_feature.apk", apk(packageName, "feature", extraEntries = mapOf("META-INF/androidx.compose.ui_ui.version" to "1.8")))
    assertTrue(info.scanFeatures().flags and Features.JETPACK_COMPOSE != 0)
    val detail = GlobalContext.get().get<GetAppDetailFeaturesUseCase>()(info, -1, isApk = true)
    assertFalse(detail.features.any { it.featureType == Features.JETPACK_COMPOSE })
  }

  @Test
  fun archiveFeaturesIgnoreInstalledCacheAndLauncher() = runBlocking {
    val owner = instrumentation.targetContext.packageName
    val file = write("split_config.resources.apk", apk(owner, "config.resources", payload = true))
    val archive = checkNotNull(GetArchivePackageInfoUseCase()(file))
    val koin = GlobalContext.get()
    val appList = object : AppListRepository by koin.get<AppListRepository>() {
      override suspend fun updateFeatures(updates: List<FeatureUpdate>) {
        error("Reading an archive wrote feature flags: $updates")
      }
    }
    val useCase = GetAppDetailFeaturesUseCase(appList, koin.get())
    for (cached in listOf(-1, Features.SPLIT_APKS)) {
      val result = useCase(archive, cachedFeatures = cached, isApk = true)
      val types = result.features.map { it.featureType }
      assertFalse(Features.SPLIT_APKS in types)
      assertFalse(Features.Ext.APPLICATION_INSTALL_SOURCE in types)
      assertFalse(Features.Ext.APPLICATION_ICONS in types)
      assertTrue(result.appIcons.isEmpty())
    }
  }

  @Test
  fun nativeValidationUsesOnlyMatchingDeclaredSplitsAndSkipsPreviewFiles() {
    val owner = instrumentation.targetContext.packageName
    val info = packageInfo(write("base.apk", apk(owner)))
    val valid = write("split_feature.apk", flutterSplit(owner))
    val foreign = write("foreign.apk", flutterSplit("other.app"))
    fun matches(source: AnalysisSource) = RulesRepository
      .checkNativeLibValidations(source, listOf("libapp.so"), null, {}, {})
      .getValue("libapp.so")

    info.applicationInfo!!.splitSourceDirs = arrayOf(foreign.path)
    assertFalse(matches(AnalysisSource.Archive(info)))
    info.applicationInfo!!.splitSourceDirs = arrayOf(foreign.path, valid.path)
    assertTrue(matches(AnalysisSource.Archive(info)))
    assertTrue(matches(AnalysisSource.Installed(info)))
    assertFalse(matches(AnalysisSource.Preview(info)))
  }

  @Test
  fun elfDetailUsesTheSelectedMemberEvenWhenAnInstallationOrSiblingHasTheSameName() = runBlocking {
    val owner = instrumentation.targetContext.packageName
    val path = "lib/arm64-v8a/libshared.so"

    fun entry(symbols: Boolean): Map<String, ByteArray> {
      // ELF64 section 0 is reserved. Section 1 links to the string table in section 2.
      val count = if (symbols) 3 else 1
      val elf = ByteBuffer.allocate(96 + count * 64).order(ByteOrder.LITTLE_ENDIAN)
      elf.put("\u007fELF".encodeToByteArray()).put(2).put(1).put(1)
      elf.putShort(16, 3).putShort(18, 183).putInt(20, 1)
      elf.putLong(40, 96).putShort(52, 64).putShort(58, 64).putShort(60, count.toShort())
      if (symbols) {
        // One undefined symbol at offset 64 and an empty string at offset 88.
        val symtab = 96 + 64
        elf.putInt(symtab + 4, 2).putLong(symtab + 24, 64).putLong(symtab + 32, 24)
        elf.putInt(symtab + 40, 2).putInt(symtab + 44, 1).putLong(symtab + 48, 8).putLong(symtab + 56, 24)
        val strtab = symtab + 64
        elf.putInt(strtab + 4, 3).putLong(strtab + 24, 88).putLong(strtab + 32, 1).putLong(strtab + 48, 1)
      }
      return mapOf(path to elf.array())
    }
    val info = packageInfo(write("base.apk", apk(owner, binaryEntries = entry(false))))
    val feature = write("feature.apk", apk(owner, "feature", binaryEntries = entry(true)))
    val other = write("other.apk", apk("another.app", "foreign", binaryEntries = entry(true)))
    info.applicationInfo!!.splitSourceDirs = arrayOf(other.path, feature.path)
    val archive = AnalysisSource.Archive(info)
    val reader = GlobalContext.get().get<DetailItemResolver>()
    assertEquals(true, reader.getElfDetail(archive, path, "base.apk")?.isStripped)
    assertEquals(false, reader.getElfDetail(archive, path, feature.name)?.isStripped)
    assertEquals(true, reader.getElfDetail(archive, path, null)?.isStripped)
    assertNull(reader.getElfDetail(archive, path, other.name))
    assertNull(reader.getElfDetail(archive, path, "../feature.apk"))
    assertNull(reader.getElfDetail(AnalysisSource.Preview(info), path, feature.name))
  }

  @Test
  fun nativeTabsRetryIncompleteSelectedAbiAndKeepBaseLibraries() = runBlocking {
    fun lib(name: String) = mapOf("lib/arm64-v8a/$name" to "not-elf")
    val base = write("base.apk", apk(packageName, extraEntries = lib("libbase.so")))
    val info = checkNotNull(GetArchivePackageInfoUseCase()(base))
    info.applicationInfo!!.splitSourceDirs = arrayOf(File(directory, "feature.apk").path)
    val state = DetailPackageState(DetailAnalysisTarget.Archive(base.path)).apply { packageInfo = info }
    val features = DetailFeatureState().apply { emitAbiBundle(AppDetailAbi(ARMV8, listOf(ARMV8))) }
    val loader = GlobalContext.get().get<DetailContentLoader>()
    val content = loader.contentState
    suspend fun load(): Set<String> {
      coroutineScope { loader.initSoAnalysisData(this, features, state) }
      coroutineScope { loader.loadSoAnalysisData(this, state, ARMV8_STRING) }
      return content.nativeLibItems.value.orEmpty().mapTo(mutableSetOf()) { it.item.name }
    }
    assertEquals(setOf("libbase.so"), load())
    assertNull(content.cachedNativeLibItems(ARMV8_STRING, true))
    assertNull(content.cachedNativeLibItems(ARMV8_STRING, false))
    write("feature.apk", apk(packageName, "feature", extraEntries = lib("libfeature.so")))
    assertEquals(setOf("libbase.so", "libfeature.so"), load())
    assertNotNull(content.cachedNativeLibItems(ARMV8_STRING, true) ?: content.cachedNativeLibItems(ARMV8_STRING, false))
  }

  @Test
  fun detailRetriesMissingSplitInSameSession() = runBlocking {
    val owner = instrumentation.targetContext.packageName
    val base = write("base.apk", apk(owner))
    val info = checkNotNull(GetArchivePackageInfoUseCase()(base))
    info.applicationInfo!!.splitSourceDirs = arrayOf(File(directory, "feature.apk").path)
    val state = DetailPackageState(DetailAnalysisTarget.Archive(base.path)).apply { packageInfo = info }
    val loader = GlobalContext.get().get<DetailContentLoader>()
    loader.contentState.emitNativeLibTabs(mapOf(ARMV8_STRING to listOf(LibStringItem("libapp.so"))))
    suspend fun load() = coroutineScope {
      loader.loadSoAnalysisData(this, state, ARMV8_STRING)
    }
    load()
    assertNull(loader.contentState.nativeLibItems.value!!.single().rule)
    write("feature.apk", flutterSplit(owner))
    load()
    assertNotNull(loader.contentState.nativeLibItems.value!!.single().rule)
  }

  private fun flutterSplit(owner: String): ByteArray {
    val dex = classDex("Lio/flutter/FlutterInjector;")
    return apk(owner, "feature", dex = dex)
  }

  @Test
  fun installedDetailRetriesHistoricalMasksAndKeepsEvidenceWhenFilesDisappear() = runBlocking {
    val owner = instrumentation.targetContext.packageName
    val file = write("base.apk", apk(owner, extraEntries = mapOf("META-INF/androidx.compose.ui_ui.version" to "1.0.0")))
    val info = packageInfo(file)
    info.applicationInfo!!.apply { flags = flags or ApplicationInfo.FLAG_INSTALLED }
    val koin = GlobalContext.get()
    val writes = mutableListOf<FeatureUpdate>()
    val repository = object : AppListRepository by koin.get<AppListRepository>() {
      override suspend fun updateFeatures(updates: List<FeatureUpdate>) {
        writes.addAll(updates)
      }
    }
    val installed = object : InstalledAppRepository by koin.get<InstalledAppRepository>() {
      override fun getInstallSource(packageName: String): Nothing = error("Detail scan queried the installer for $packageName")
    }
    val useCase = GetAppDetailFeaturesUseCase(repository, installed)
    val initial = useCase(info, cachedFeatures = CURRENT_FEATURE_SCAN, isApk = false)
    assertTrue(initial.features.any { it.featureType == Features.Ext.APPLICATION_INSTALL_SOURCE })
    assertTrue(writes.isEmpty())
    val refreshed = useCase(info, cachedFeatures = 1 shl 29, isApk = false)
    assertTrue(refreshed.features.any { it.featureType == Features.JETPACK_COMPOSE })
    assertEquals(1, writes.size)

    val damaged = write("damaged.apk", apk(owner, extraEntries = mapOf("classes.dex" to "truncated")))
    info.applicationInfo!!.sourceDir = damaged.path
    val cached = Features.JETPACK_COMPOSE
    val partial = useCase(info, cachedFeatures = cached, isApk = false)
    assertEquals(2, writes.size)
    assertFalse(writes.last().complete)
    assertTrue(partial.features.any { it.featureType == cached })

    info.applicationInfo!!.sourceDir = File(directory, "missing.apk").path
    val missing = useCase(info, cachedFeatures = cached, isApk = false)
    assertTrue(missing.features.any { it.featureType == cached })
  }

  @Test
  fun bundledFontsFollowTheOpenedArchiveAndIgnoreCachedFeatureBits() = runBlocking {
    val useCase = GlobalContext.get().get<GetAppDetailFeaturesUseCase>()
    val header = "OTTO\u0000\u0001\u0000\u0010\u0000\u0000\u0000\u0000"
    val fontEntries = mapOf("res/RV.otf" to header)
    val splitBytes = apk(packageName, "config.resources", extraEntries = fontEntries)
    for (xapk in listOf(false, true)) {
      val info = archive(xapk, splitBytes)
      val features = useCase(info, cachedFeatures = 0, isApk = true).features
      val font = features.single { it.featureType == Features.Ext.BUNDLED_FONTS }.bundledFonts.single()
      assertEquals(info.applicationInfo!!.splitSourceDirs!!.single(), font.apkPath)
      assertEquals("res/RV.otf", font.entryName)
    }

    val owner = instrumentation.targetContext.packageName
    val base = packageInfo(write("base.apk", apk(owner)))
    val split = write("split_config.fonts.apk", apk(owner, "config.fonts", extraEntries = fontEntries))
    base.applicationInfo!!.enabled = false
    val standalone = useCase(base, cachedFeatures = 0, isApk = true)
    assertFalse(standalone.features.any { it.featureType == Features.Ext.BUNDLED_FONTS })

    val installed = useCase(base, cachedFeatures = 0, isApk = false)
    val feature = installed.features.single { it.featureType == Features.Ext.BUNDLED_FONTS }
    val koin = GlobalContext.get()
    val facts = readPackageFeatures(AnalysisSource.Installed(base), koin.get(), koin.get())
    assertTrue(facts.toEvidence().any { it.name == "bundled_fonts" })
    assertEquals(feature.bundledFonts, facts.fonts)
    val font = feature.bundledFonts.single()
    assertEquals(split.path, font.apkPath)
    assertEquals("res/RV.otf", font.entryName)
  }

  @Test
  fun disabledXapkCountsFeatureWithItsOriginalFilename() = runBlocking {
    val base = apk(packageName) { ns -> attr(ns, "enabled", android.R.attr.enabled, null, XmlValue.flag(false)) }
    val feature = apk(packageName, "feature")
    val archive = archive(xapk = true, split = feature, base = base, splitName = "feature.apk")
    assertFalse(archive.applicationInfo!!.enabled)
    val size = GetAppDetailPackageSizeUseCase()(archive, apkPreviewInfo = null, isApkPreview = false, isApk = true)
    assertEquals(setOf("$packageName.apk", "feature.apk"), size.files.map { it.name }.toSet())
    assertEquals((base.size + feature.size).toLong(), size.totalSize)
    assertTrue(size.hasSplits)
  }

  @Test
  fun launcherDrawableIsLoadedFromFeatureResources() = runBlocking {
    val asset = "assets/archive-header-versions.zip"
    shell("unzip -o -d ${directory.path} ${instrumentation.context.applicationInfo.sourceDir} $asset")
    shell("unzip -o -d ${directory.path} ${File(directory, asset).path} first.apks")
    shell("unzip -o -d ${directory.path} ${directory.path}/first.apks base.apk")
    val fixture = File(directory, "base.apk")
    shell("chmod 644 ${fixture.path}")
    val original = packageInfo(fixture)
    val icon = original.applicationInfo!!.icon
    assertTrue(icon != 0)
    val table = ZipFile(fixture).use { zip -> zip.getInputStream(zip.getEntry("resources.arsc")).use { it.readBytes() } }
    // Place the fixture's real red drawable exclusively in the feature, with a resource-free base.
    val base = apk(original.packageName)
    val feature = apk(original.packageName, "feature", resourceTable = table) { ns ->
      launcherActivity(ns, ".FromFeature", filterIcon = icon)
    }
    val file = write("launcher.apks", zip(mapOf("base.apk" to base, "split_feature.apk" to feature)))
    val archive = checkNotNull(GetArchivePackageInfoUseCase()(file))
    val features = GlobalContext.get().get<GetAppDetailFeaturesUseCase>()(archive, cachedFeatures = -1, isApk = true)
    val drawable = features.appIcons.single { !it.isMonochrome }.drawable
    assertEquals(Color.RED, drawable.toBitmap(24, 24).getPixel(12, 12))

    val wrongVersion = apk(original.packageName, "feature", version = 2, resourceTable = table)
    val bad = write("stale.apks", zip(mapOf("base.apk" to base, "split_feature.apk" to wrongVersion)))
    val rejected = checkNotNull(GetArchivePackageInfoUseCase().read(bad))
    val app = rejected.packageInfo.applicationInfo!!
    app.icon = icon
    val header = GlobalContext.get().get<DetailPresentationLoader>().loadArchiveIdentity(rejected.packageInfo, rejected.source)
    assertNull(header.icon)
    assertEquals(1, app.splitSourceDirs!!.size)
    assertEquals(1, app.splitPublicSourceDirs!!.size)
  }

  @Test
  fun archiveLauncherIconsIncludeFilterOverridesAndFeatureAliases() = runBlocking {
    val filterIcon = android.R.drawable.ic_menu_camera
    val aliasIcon = android.R.drawable.ic_menu_compass
    val targetIcon = android.R.drawable.ic_menu_gallery
    val base = apk(packageName) { ns ->
      launcherActivity(ns, ".Base", filterIcon = filterIcon)
    }
    fun feature(owner: String): ByteArray = apk(owner, "feature") { ns ->
      child(null, "activity").apply {
        attr(ns, "name", android.R.attr.name, null, XmlValue.text(".Target"))
        attr(ns, "icon", android.R.attr.icon, null, XmlValue.reference(targetIcon))
      }
      launcherActivity(ns, ".Explicit", target = ".Target", icon = aliasIcon)
      launcherActivity(ns, ".Inherited", target = ".Target")
      launcherActivity(ns, ".Duplicate", target = ".Target", filterIcon = filterIcon)
      launcherActivity(ns, ".NotLauncher", icon = android.R.drawable.ic_menu_delete, category = Intent.CATEGORY_DEFAULT)
    }
    val valid = archive(xapk = false, split = feature(packageName), base = base)
    assertEquals(setOf(filterIcon, aliasIcon, targetIcon), valid.archiveLauncherIconIds {})
    val features = GlobalContext.get().get<GetAppDetailFeaturesUseCase>()(valid, cachedFeatures = -1, isApk = true)
    assertEquals(3, features.appIcons.count { !it.isMonochrome })
    assertTrue(features.features.any { it.featureType == Features.Ext.APPLICATION_ICONS })

    val mixed = archive(xapk = false, split = feature("com.example.unrelated"), base = base)
    assertTrue(mixed.archiveLauncherIconIds {}.isEmpty())
    val standalone = checkNotNull(GetArchivePackageInfoUseCase()(write("base-only.apk", base)))
    assertEquals(setOf(filterIcon), standalone.archiveLauncherIconIds {})
  }

  private fun XmlTag.launcherActivity(
    ns: String,
    name: String,
    target: String? = null,
    icon: Int = 0,
    filterIcon: Int = 0,
    category: String = Intent.CATEGORY_LAUNCHER
  ) {
    child(null, if (target == null) "activity" else "activity-alias").apply {
      attr(ns, "name", android.R.attr.name, null, XmlValue.text(name))
      attr(ns, "exported", android.R.attr.exported, null, XmlValue.flag(true))
      if (target != null) attr(ns, "targetActivity", android.R.attr.targetActivity, null, XmlValue.text(target))
      if (icon != 0) attr(ns, "icon", android.R.attr.icon, null, XmlValue.reference(icon))
      child(null, "intent-filter").apply {
        if (filterIcon != 0) attr(ns, "icon", android.R.attr.icon, null, XmlValue.reference(filterIcon))
        child(null, "action").apply {
          attr(ns, "name", android.R.attr.name, Intent.ACTION_MAIN, XmlValue.text(Intent.ACTION_MAIN))
        }
        child(null, "category").apply {
          attr(ns, "name", android.R.attr.name, category, XmlValue.text(category))
        }
      }
    }
  }

  @Test
  fun standaloneXposedModuleUsesOnlyItsOwnModuleFiles() = runBlocking {
    val context = instrumentation.targetContext
    val owner = context.packageName
    val moduleEntries = mapOf(
      "META-INF/xposed/module.prop" to "minApiVersion=101\ntargetApiVersion=102\ndescription=Archive module",
      "META-INF/xposed/java_init.list" to "example.ArchiveEntry",
      "META-INF/xposed/scope.list" to owner
    )
    val file = write("split_module.apk", apk(owner, "module", extraEntries = moduleEntries))
    val archive = checkNotNull(GetArchivePackageInfoUseCase()(file))
    val koin = GlobalContext.get()
    val features = koin.get<GetAppDetailFeaturesUseCase>()(archive, cachedFeatures = -1, isApk = true)
    assertTrue(features.features.any { it.featureType == Features.XPOSED_MODULE })
    val resolver = DetailAppInfoResolver(context, koin.get(), owner, koin.get(), koin.get(), koin.get()) { _, _ ->
      error("Archive module queried installed settings")
    }
    val module = checkNotNull(resolver.getXposedModuleInfo(archive, isApk = true))
    assertEquals("101", module.minVersion)
    assertEquals("102", module.targetVersion)
    assertEquals("Archive module", module.description)
    assertEquals("example.ArchiveEntry", module.javaInitClasses)
    assertEquals(owner, module.appName)
    val scope = checkNotNull(module.defaultScope).single()
    assertEquals(owner, scope.packageName)
    assertEquals(owner, scope.label)
    assertNull(scope.packageInfo)
    assertNull(module.settingsIntent)
  }

  @Test
  fun standaloneComponentWithUnresolvedFlagsIsDisplayedAsEnabled() = runBlocking {
    val context = instrumentation.targetContext
    val file = write(
      "flags.apk",
      apk(context.packageName, "feature", targetSdk = 29) { ns ->
        val missing = XmlValue.reference(R.bool.app_functions_enabled)
        for (componentName in listOf(".ResourceFlags", ".Disabled", ".Exported", ".Defaults")) {
          child(null, "activity").apply {
            attr(ns, "name", android.R.attr.name, null, XmlValue.text(componentName))
            if (componentName != ".Defaults") {
              // This resource belongs to the installed app, not the selected APK.
              val enabled = if (componentName == ".Disabled") XmlValue.flag(false) else missing
              val exported = if (componentName == ".Exported") XmlValue.flag(true) else missing
              attr(ns, "enabled", android.R.attr.enabled, null, enabled)
              attr(ns, "exported", android.R.attr.exported, null, exported)
            }
            child(null, "intent-filter").apply {
              child(null, "action").apply {
                attr(ns, "name", android.R.attr.name, null, XmlValue.text("example.ACTION"))
              }
            }
          }
        }
      }
    )
    val prepare = PrepareApkAnalysisPackageUseCase(context.contentResolver, GetArchivePackageInfoUseCase())
    val prepared = prepare(context.cacheDir, Uri.fromFile(file)) as PrepareApkAnalysisPackageUseCase.Result.Available
    try {
      val content = GlobalContext.get().get<DetailContentResolver>()
      val chips = content.getComponentChips(prepared.packageInfo, isApk = true, unresolvedFlags = prepared.archive.unresolvedFlags)
      val unknown = chips.activities.single { it.item.name == ".ResourceFlags" }
      val implicit = chips.activities.single { it.item.name == ".Defaults" }
      assertEquals(EXPORTED, implicit.item.source)
      val options = AdvancedOptions.MARK_DISABLED or AdvancedOptions.MARK_EXPORTED
      val displays = chips.activities.associate { chip ->
        chip.item.name to LibStringComponentItemDisplay.create(chip, ACTIVITY, options, processMode = false)
      }
      assertTrue(unknown.labels.isEmpty())
      assertEquals(Decoration.Plain, displays.getValue(".ResourceFlags").name.decoration)
      assertEquals(".ResourceFlags", displays.getValue(".ResourceFlags").contentDescription)
      assertEquals(Decoration.Disabled, displays.getValue(".Disabled").name.decoration)
      assertEquals(Decoration.Exported, displays.getValue(".Exported").name.decoration)
    } finally {
      prepared.file.deleteApkAnalysisCache()
    }
  }

  @Test
  fun standaloneTypedMetadataDrivesXposedAndNativeActivityLabels() = runBlocking {
    val context = instrumentation.targetContext
    val libraries = mapOf("lib/$ARMV8_STRING/libselected.so" to "fixture")
    val file = write(
      "metadata.apk",
      apk(packageName, "module", extraEntries = libraries) { ns ->
        fun XmlTag.metadata(name: String, value: XmlValue, resource: Int? = null) {
          child(null, "meta-data").apply {
            attr(ns, "name", android.R.attr.name, null, XmlValue.text(name))
            attr(ns, "value", android.R.attr.value, null, value)
            if (resource != null) attr(ns, "resource", android.R.attr.resource, null, XmlValue.reference(resource))
          }
        }
        metadata("xposedmodule", XmlValue.flag(true))
        metadata("integer", XmlValue.number(11))
        metadata("float", XmlValue.float(1.25f))
        metadata("stringResource", XmlValue.reference(android.R.string.ok))
        metadata("resourceId", XmlValue.flag(false), resource = android.R.string.ok)
        metadata("android.app.lib_name", XmlValue.text("application"))
        child(null, "activity").apply {
          attr(ns, "name", android.R.attr.name, null, XmlValue.text("android.app.NativeActivity"))
          metadata("android.app.lib_name", XmlValue.text("selected"))
        }
      }
    )
    val info = checkNotNull(GetArchivePackageInfoUseCase()(file))
    val values = checkNotNull(info.applicationInfo?.metaData)
    assertTrue(values.getBoolean("xposedmodule"))
    assertEquals(11, values.getInt("integer"))
    assertEquals(1.25f, values.getFloat("float"), 0f)
    assertEquals(context.getString(android.R.string.ok), values.getString("stringResource"))
    assertEquals(android.R.string.ok, values.getInt("resourceId"))
    assertEquals("application", values.getString("android.app.lib_name"))
    assertEquals("selected", info.activities.orEmpty().single().metaData?.getString("android.app.lib_name"))
    val koin = GlobalContext.get()
    val features = koin.get<GetAppDetailFeaturesUseCase>()(info, cachedFeatures = -1, isApk = true)
    assertTrue(features.features.any { it.featureType == Features.XPOSED_MODULE })
    val repository = object : InstalledAppRepository by koin.get<InstalledAppRepository>() {
      override fun getPackageInfo(packageName: String, flags: Int, resolveFrozenArchiveInfo: Boolean): PackageInfo? {
        error("Archive NativeActivity queried installed package $packageName")
      }
    }
    val content = DetailContentResolver(context, org.koin.core.context.GlobalContext.get().get(), repository, RulesRepository)
    suspend fun nativeLibraryLabels(archive: PackageInfo): List<String> {
      val rows = content.getNativeLibraries(archive, null, isApk = true, isApkPreview = false, abi = ARMV8)
      val chips = content.buildChipList(
        AnalysisSource.Archive(archive),
        null,
        tab = ARMV8_STRING,
        items = rows.itemsByAbi.getValue(ARMV8_STRING),
        sortBySize = false
      )
      return chips.single { it.item.name == "libselected.so" }.labels
    }
    assertTrue("NativeActivity" in nativeLibraryLabels(info))
    val base = write("base_no_activity.apk", apk(context.packageName, extraEntries = libraries))
    val noActivity = checkNotNull(GetArchivePackageInfoUseCase()(base))
    assertFalse("NativeActivity" in nativeLibraryLabels(noActivity))
  }

  @Test
  fun standaloneSplitsOnlyExposeTheSelectedFilesManifestAndPayload() = runBlocking {
    val context = instrumentation.targetContext
    val owner = context.packageName
    val feature = write(
      "split_feature.apk",
      apk(owner, "feature", provider = true, majorVersion = 1, targetSdk = 29) { ns ->
        child(null, "activity").apply {
          attr(ns, "name", android.R.attr.name, null, XmlValue.text(".Feature"))
          attr(ns, "process", android.R.attr.process, null, XmlValue.text(":feature"))
        }
        child(null, "activity-alias").apply {
          attr(ns, "name", android.R.attr.name, null, XmlValue.text(".Launcher"))
          attr(ns, "targetActivity", android.R.attr.targetActivity, null, XmlValue.text(".Feature"))
          attr(ns, "enabled", android.R.attr.enabled, null, XmlValue(TypedValue.TYPE_INT_BOOLEAN, 0))
          attr(ns, "icon", android.R.attr.icon, null, XmlValue(TypedValue.TYPE_REFERENCE, android.R.drawable.ic_menu_camera))
          child(null, "intent-filter").apply {
            child(null, "action").apply {
              attr(ns, "name", android.R.attr.name, null, XmlValue.text("android.intent.action.MAIN"))
            }
          }
        }
        child(null, "service").apply {
          attr(ns, "name", android.R.attr.name, null, XmlValue.text(".PrivateService"))
          attr(ns, "exported", android.R.attr.exported, null, XmlValue(TypedValue.TYPE_INT_BOOLEAN, 0))
          child(null, "intent-filter")
        }
      }
    )
    val config = write("split_config.resources.apk", apk(owner, "config.resources", payload = true, targetSdk = null))
    val prepare = PrepareApkAnalysisPackageUseCase(context.contentResolver, GetArchivePackageInfoUseCase())
    val header = GlobalContext.get().get<DetailPresentationLoader>()
    val content = GlobalContext.get().get<DetailContentResolver>()
    for (selected in listOf(feature, config)) {
      val result = prepare(context.cacheDir, Uri.fromFile(selected)) as PrepareApkAnalysisPackageUseCase.Result.Available
      try {
        val parsed = result.packageInfo
        val app = requireNotNull(parsed.applicationInfo)
        assertEquals(owner, parsed.packageName)
        assertEquals(result.file.path, app.sourceDir)
        assertEquals(result.file.path, app.publicSourceDir)
        assertTrue(app.splitSourceDirs.isNullOrEmpty())
        assertTrue(parsed.splitNames.isNullOrEmpty())
        assertTrue(parsed.receivers.isNullOrEmpty())
        val providers = parsed.providers.orEmpty().map { it.name }
        assertEquals(if (selected == feature) listOf("org.jetbrains.compose.resources.AndroidContextProvider") else emptyList(), providers)
        assertEquals(if (selected == feature) (1L shl 32) + 1 else 1L, parsed.longVersionCode)
        assertFalse(parsed.usesComposeMultiplatformResources())
        assertTrue(selected.readBytes().contentEquals(result.file.readBytes()))
        val signatures = content.getSignatureChips(parsed, isApk = true)
        assertTrue("An unsigned split must not inherit the installed app's signer", signatures.items.isEmpty())
        assertTrue(signatures.verificationUnavailable)
        if (selected == feature) {
          val activities = parsed.activities.orEmpty().associateBy { it.name }
          val activity = activities.getValue("$owner.Feature")
          assertFalse(activity.exported)
          assertTrue(activity.enabled)
          assertEquals("$owner:feature", activity.processName)
          val alias = activities.getValue("$owner.Launcher")
          assertTrue(alias.exported)
          assertFalse(alias.enabled)
          assertEquals(activity.name, alias.targetActivity)
          assertEquals(activity.processName, alias.processName)
          assertEquals(android.R.drawable.ic_menu_camera, alias.icon)
          assertFalse(parsed.services.orEmpty().single().exported)
          assertEquals("$owner.resources", parsed.providers.orEmpty().single().authority)
        } else {
          assertTrue(parsed.activities.isNullOrEmpty())
          assertTrue(parsed.services.isNullOrEmpty())
          val state = DetailPackageState(DetailAnalysisTarget.Archive(selected.name), selected.name)
          for (showAndroidVersion in listOf(false, true)) {
            val extra = header.buildAppDetailHeaderExtraInfo(state, parsed, showAndroidVersion)
            assertEquals("?", extra.targetSdkInfo)
            assertEquals("?", extra.compileSdkInfo)
            assertEquals(if (showAndroidVersion) "24 (7.0)" else "24", extra.minSdkInfo)
          }
        }
      } finally {
        result.file.deleteApkAnalysisCache()
      }
      assertTrue("The bundle member must survive closing its detail", selected.isFile)
    }
  }

  private fun assertArchivePackageIsolation(xapk: Boolean) {
    val own = archive(xapk, apk(packageName, "config.resources", payload = true))
    assertTrue("Valid same-package archive", own.usesComposeMultiplatformResources())
    val mixed = archive(xapk, apk("com.example.unrelated", "config.resources", payload = true))
    assertFalse("Mixed-package archive", mixed.usesComposeMultiplatformResources())
  }

  @Test
  fun archiveRequiresMatchingVersionAndUniqueSplitIdentity() {
    for (split in listOf(
      apk(packageName, "config.resources", version = 2, payload = true),
      apk(packageName, "config.resources", majorVersion = 1, payload = true),
      apk(packageName, payload = true)
    )) {
      assertFalse(archive(false, split).usesComposeMultiplatformResources())
    }
    val base = write("base.apk", apk(packageName, provider = true))
    val split = apk(packageName, "config.resources", payload = true)
    val info = packageInfo(base).apply {
      applicationInfo!!.splitSourceDirs = arrayOf(
        write("split_one.apk", split).path,
        write("split_two.apk", split).path
      )
    }
    assertFalse(info.usesComposeMultiplatformResources())
  }

  @Test
  fun missingComposePayloadDoesNotReadManifestEvenWithProvider() {
    val base = write("base.apk", apk(packageName, provider = true))
    ZipFileCompat(base).use { zip ->
      var reads = 0
      val tracking = object : IZipFile by zip {
        override fun getInputStream(entry: ZipEntry) = zip.getInputStream(entry).also { reads++ }
      }
      assertFalse(packageInfo(base).usesComposeMultiplatformResources(tracking))
      assertEquals(0, reads)
    }
  }

  @Test
  fun frozenPackageRecoversResourceSplitWhenMetadataIsMissing() {
    val base = write("base.apk", apk(packageName, provider = true))
    write("split_config.resources.apk", apk(packageName, "config.resources", payload = true))
    val info = packageInfo(base).apply {
      applicationInfo!!.splitSourceDirs = null
    }
    assertFalse("Active packages use their declared split set", info.usesComposeMultiplatformResources())
    info.applicationInfo!!.enabled = false
    assertTrue(info.usesComposeMultiplatformResources())
    ZipFileCompat(base).use { zip ->
      assertTrue(info.usesComposeMultiplatformResources(zip))
      assertNotNull("Caller-owned ZIP must remain open", zip.getEntry("AndroidManifest.xml"))
    }
    info.applicationInfo!!.splitSourceDirs = arrayOf(File(directory, "missing.apk").path)
    assertFalse("Recovery cannot hide a missing declared split", info.usesComposeMultiplatformResources())
    info.applicationInfo!!.splitSourceDirs = null
    write("split_config.resources.apk", apk("com.example.unrelated", "config.resources", payload = true))
    assertFalse("Recovered splits must also belong to the package", info.usesComposeMultiplatformResources())
  }

  @Test
  fun incompleteOrUnreadableSetCannotProducePositiveResult() {
    val base = write("base.apk", apk(packageName, provider = true, payload = true))
    val info = packageInfo(base).apply {
      applicationInfo!!.splitSourceDirs = arrayOf(File(directory, "missing.apk").path)
    }
    assertFalse(info.usesComposeMultiplatformResources())
    info.applicationInfo!!.splitSourceDirs = arrayOf(write("broken.apk", byteArrayOf(1, 2, 3)).path)
    assertFalse(info.usesComposeMultiplatformResources())
    info.applicationInfo!!.splitSourceDirs = arrayOf(write("no-manifest.apk", zip(mapOf("asset" to byteArrayOf(1)))).path)
    assertFalse(info.usesComposeMultiplatformResources())
  }

  @Test
  fun detailAndArchiveComparisonAgreeOnFieldsAndPreserveTheirOwnIdentity() = runBlocking {
    val koin = GlobalContext.get()
    val cache = instrumentation.targetContext.cacheDir
    val compare = koin.get<BuildArchiveSnapshotItemUseCase>()
    val before = write("before.apk", apk(packageName, version = 1, targetSdk = 29))
    val after = write("after.apk", apk(packageName, version = 2, targetSdk = 35, provider = true))
    val left = requireNotNull(compare(Uri.fromFile(before), cache, 48) { error("Insufficient space") })
    val right = requireNotNull(compare(Uri.fromFile(after), cache, 48) { error("Insufficient space") })
    val pair = koin.get<SnapshotComparisonWorkflow>().buildPairDiff(left.snapshotItem, right.snapshotItem)
    val read = GetArchivePackageInfoUseCase()
    val detail = koin.get<BuildPackageComparisonSnapshotItemUseCase>()(requireNotNull(read(before)), requireNotNull(read(after)))
    assertEquals("$packageName/$packageName", pair.packageName)
    assertEquals(-1L, pair.updateTime)
    assertEquals(packageName, detail.packageName)
    assertEquals(1L, detail.versionCodeDiff.old)
    assertEquals(2L, detail.versionCodeDiff.new)
    assertEquals(29, detail.targetApiDiff.old.toInt())
    assertEquals(35, detail.targetApiDiff.new?.toInt())
    assertTrue(detail.providersDiff.new.orEmpty().contains("AndroidContextProvider"))
    assertEquals(pair.copy(packageName = packageName, updateTime = detail.updateTime), detail)
  }

  @Test
  fun comparingApksAndXapkPreservesAnOpenDetailImport() = runBlocking {
    val koin = GlobalContext.get()
    val prepare = koin.get<PrepareApkAnalysisPackageUseCase>()
    val compare = koin.get<BuildArchiveSnapshotItemUseCase>()
    val cache = instrumentation.targetContext.cacheDir
    val base = apk(packageName, version = 42, provider = true)
    val split = apk(packageName, "config.resources", version = 42, payload = true)
    val apks = writeArchive(false, split, base)
    val detail = prepare(cache, Uri.fromFile(apks)) as PrepareApkAnalysisPackageUseCase.Result.Available
    try {
      for (file in listOf(apks, writeArchive(true, split, base))) {
        val snapshot = requireNotNull(compare(Uri.fromFile(file), cache, 48) { error("Insufficient space") }).snapshotItem
        assertEquals(packageName, snapshot.packageName)
        assertEquals(42L, snapshot.versionCode)
        assertEquals(base.size.toLong() + split.size, snapshot.packageSize)
        assertTrue(detail.packageInfo.usesComposeMultiplatformResources())
      }
    } finally {
      detail.file.deleteApkAnalysisCache()
    }
  }

  private fun archive(
    xapk: Boolean,
    split: ByteArray,
    base: ByteArray = apk(packageName, provider = true),
    splitName: String? = null
  ): PackageInfo = checkNotNull(GetArchivePackageInfoUseCase()(writeArchive(xapk, split, base, splitName)))

  private fun writeArchive(
    xapk: Boolean,
    split: ByteArray,
    base: ByteArray,
    requestedSplitName: String? = null,
    undeclared: ByteArray? = null
  ): File {
    val splitName = requestedSplitName ?: if (xapk) "config.resources.apk" else "split_config.resources.apk"
    val baseName = if (xapk) "$packageName.apk" else "base.apk"
    val entries = linkedMapOf(
      baseName to base,
      splitName to split
    )
    if (undeclared != null) entries[if (xapk) "split_undeclared.apk" else "sidecar.apk"] = undeclared
    if (xapk) {
      entries["manifest.json"] = """
        {
          "xapk_version": 2, "package_name": "$packageName", "name": "CMP fixture",
          "version_code": 1, "version_name": "1", "split_configs": ["config.resources"],
          "split_apks": [
            {"file": "$baseName", "id": "base"},
            {"file": "$splitName", "id": "config.resources"}
          ]
        }
      """.trimIndent().toByteArray()
    }
    return write("${Uuid.random()}.${if (xapk) "xapk" else "apks"}", zip(entries))
  }

  private fun packageInfo(base: File): PackageInfo {
    return checkNotNull(
      instrumentation.targetContext.packageManager.getPackageArchiveInfo(base.path, PackageManager.GET_PROVIDERS)
    ).apply {
      applicationInfo!!.sourceDir = base.path
      applicationInfo!!.publicSourceDir = base.path
    }
  }

  private fun apk(
    name: String,
    split: String? = null,
    version: Int = 1,
    majorVersion: Int = 0,
    provider: Boolean = false,
    payload: Boolean = false,
    applicationPackage: String? = null,
    targetSdk: Int? = 36,
    extraEntries: Map<String, String> = emptyMap(),
    binaryEntries: Map<String, ByteArray> = emptyMap(),
    resourceTable: ByteArray? = null,
    dex: ByteArray? = null,
    configureApplication: XmlTag.(String) -> Unit = {}
  ): ByteArray {
    val android = "http://schemas.android.com/apk/res/android"
    val writer = XmlFixture()
    writer.namespace("android", android)
    val root = writer.child(null, "manifest")
    root.attr(null, "package", -1, name, XmlValue.text(name))
    root.attr(android, "versionCode", 0x0101021b, null, XmlValue(TypedValue.TYPE_INT_DEC, version))
    root.attr(android, "versionCodeMajor", 0x01010576, null, XmlValue(TypedValue.TYPE_INT_DEC, majorVersion))
    if (split != null) root.attr(null, "split", -1, split, XmlValue.text(split))
    root.child(null, "uses-sdk").apply {
      attr(android, "minSdkVersion", 0x0101020c, null, XmlValue(TypedValue.TYPE_INT_DEC, 24))
      if (targetSdk != null) {
        attr(android, "targetSdkVersion", 0x01010270, null, XmlValue(TypedValue.TYPE_INT_DEC, targetSdk))
      }
    }
    root.child(null, "application").apply {
      if (applicationPackage != null) {
        attr(null, "package", -1, applicationPackage, XmlValue.text(applicationPackage))
      }
      if (provider) {
        child(null, "provider").apply {
          attr(android, "name", 0x01010003, null, XmlValue.text("org.jetbrains.compose.resources.AndroidContextProvider"))
          attr(android, "authorities", 0x01010018, null, XmlValue.text("$name.resources"))
          attr(android, "exported", 0x01010010, null, XmlValue(TypedValue.TYPE_INT_BOOLEAN, 0))
        }
      }
      configureApplication(android)
    }
    return zip(
      buildMap {
        if (dex != null) put("classes.dex", dex)
        if (resourceTable != null) put("resources.arsc", resourceTable)
        put("AndroidManifest.xml", writer.toByteArray())
        if (payload) put("assets/composeResources/example/files/config.json", "{}".toByteArray())
        putAll(binaryEntries)
        extraEntries.forEach { (path, contents) -> put(path, contents.toByteArray()) }
      }
    )
  }

  private fun zip(entries: Map<String, ByteArray>): ByteArray {
    return ByteArrayOutputStream().apply {
      ZipOutputStream(this).use { output ->
        entries.forEach { (name, bytes) ->
          val entry = ZipEntry(name)
          if (name == "resources.arsc") {
            // The first entry's data starts at 30 + 14 bytes, a four-byte aligned offset.
            entry.method = ZipEntry.STORED
            entry.size = bytes.size.toLong()
            entry.crc = CRC32().apply { update(bytes) }.value
          }
          output.putNextEntry(entry)
          output.write(bytes)
          output.closeEntry()
        }
      }
    }.toByteArray()
  }

  private fun write(name: String, bytes: ByteArray): File {
    val file = File(directory, name)
    val pipes = instrumentation.uiAutomation.executeShellCommandRw("tee ${file.path}")
    ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]).use { it.write(bytes) }
    ParcelFileDescriptor.AutoCloseInputStream(pipes[0]).use { it.readBytes() }
    shell("chmod 644 ${file.path}")
    check(file.length() == bytes.size.toLong()) { "Fixture write failed: ${file.path}" }
    return file
  }

  private fun shell(command: String) {
    ParcelFileDescriptor.AutoCloseInputStream(
      instrumentation.uiAutomation.executeShellCommand(command)
    ).use { it.readBytes() }
  }
}
