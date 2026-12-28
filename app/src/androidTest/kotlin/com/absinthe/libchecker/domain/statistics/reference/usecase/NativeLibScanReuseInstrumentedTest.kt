package com.absinthe.libchecker.domain.statistics.reference.usecase

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.annotation.ACTION
import com.absinthe.libchecker.annotation.ET_DYN
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.constant.Constants.ARMV7
import com.absinthe.libchecker.constant.Constants.ARMV8
import com.absinthe.libchecker.constant.Constants.ERROR
import com.absinthe.libchecker.constant.Constants.NO_LIBS
import com.absinthe.libchecker.constant.options.LibReferenceOptions
import com.absinthe.libchecker.data.app.LocalAppDataSource
import com.absinthe.libchecker.data.app.LocalInstalledAppRepository
import com.absinthe.libchecker.data.app.LocalPackageChangeObserver
import com.absinthe.libchecker.database.RulesRepository
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.app.detail.abi.AppDetailAbi
import com.absinthe.libchecker.domain.app.detail.content.DetailContentResolver
import com.absinthe.libchecker.domain.app.detail.presentation.DetailAnalysisTarget
import com.absinthe.libchecker.domain.app.detail.presentation.DetailFeatureState
import com.absinthe.libchecker.domain.app.detail.presentation.DetailPackageState
import com.absinthe.libchecker.domain.app.detail.presentation.content.DetailContentLoader
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.statistics.reference.presentation.LibReferenceComputationController
import com.absinthe.libchecker.domain.statistics.reference.repository.LibReferenceSettingsRepository
import com.absinthe.libchecker.domain.statistics.reference.repository.PermissionLabelResolver
import com.absinthe.libchecker.utils.dex.DexStatsCollector
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import pxb.android.Res_value
import pxb.android.axml.AxmlWriter

@RunWith(AndroidJUnit4::class)
class NativeLibScanReuseInstrumentedTest {
  @Test
  @SdkSuppress(minSdkVersion = 31)
  fun frozenReferencesRejectForeignSplitsAndRetryRepairedLibraries() = runBlocking {
    val fixture = ReferenceFixture()
    try {
      fixture.writeApk("base.apk", "libbase.so")
      fixture.writeApk("split_feature.apk", "libsplit.so", owner = "foreign.app")
      val useCase = ComputeLibReferenceUseCase(fixture, RulesRepository)
      val config = ComputeLibReferenceUseCase.ReferenceConfig(true, LibReferenceOptions.NATIVE_LIBS)
      val apps = GetLibReferenceAppsUseCase(fixture, RulesRepository)
      val item = LCItem(fixture.info.packageName, "Test", "1", 1, 0, 0, false, ARMV8.toShort(), 0, 24, 0)
      val request = GetLibReferenceAppsUseCase.Request(listOf(item), "libsplit.so", NATIVE, true)
      val partial = checkNotNull(useCase.buildIndex(config) {})
      assertEquals(listOf("libbase.so"), partial.snapshotReferences().map { it.name })
      assertFalse(partial.complete)
      assertTrue(apps(request).items.isEmpty())
      fixture.writeApk("split_feature.apk", "libsplit.so")
      val repaired = useCase.refreshIndex(partial, config, 0) {}
      assertTrue(repaired.complete)
      assertEquals(setOf("libbase.so", "libsplit.so"), repaired.snapshotReferences().map { it.name }.toSet())
      assertEquals(listOf(item), apps(request).items)
    } finally {
      fixture.close()
    }
  }

  @Test
  @SdkSuppress(minSdkVersion = 31)
  fun missingActionIsRetriedAfterManifestRepairWithoutRescanning() = runBlocking {
    val fixture = ReferenceFixture()
    try {
      val settings = object : LibReferenceSettingsRepository by GlobalContext.get().get<LibReferenceSettingsRepository>() {
        override val threshold = 1
        override val showSystemApps = true
        override var options = LibReferenceOptions.ACTION or LibReferenceOptions.PACKAGES
      }
      val controller = LibReferenceComputationController(
        this,
        ComputeLibReferenceUseCase(fixture, RulesRepository),
        GetLibReferenceIconPackagesUseCase(fixture),
        GetLibReferenceConfigUseCase(settings),
        PermissionLabelResolver { null },
        {}
      )
      suspend fun matches() = withTimeout(10_000) {
        controller.match()
        controller.libReference.filterNotNull().first().rows
      }
      assertEquals(fixture.info.packageName, matches().single().libName)
      fixture.writeApk("base.apk", "libbase.so")
      val action = matches().single { it.type == ACTION }
      assertEquals("test.RECOVERED", action.libName)
      assertEquals(setOf(fixture.info.packageName), action.referredList)
      assertEquals(1, fixture.scans)
    } finally {
      fixture.close()
    }
  }

  @Test
  @SdkSuppress(minSdkVersion = 31)
  fun directoryChangesWithoutBroadcastKeepNativeIndexEqualToFullScan() = runBlocking {
    val fixture = ReferenceFixture()
    try {
      val context = InstrumentationRegistry.getInstrumentation().targetContext
      fixture.writeApk("base.apk", "libbase.so")
      val target = fixture.info
      target.applicationInfo!!.apply {
        flags = ApplicationInfo.FLAG_INSTALLED
        nativeLibraryDir = fixture.directory
      }
      val other = PackageInfo().apply {
        packageName = context.packageName
        applicationInfo = ApplicationInfo(context.applicationInfo)
      }
      val source = LocalAppDataSource { listOf(target, other) }
      val installed = LocalInstalledAppRepository(source, LocalPackageChangeObserver(context, source))
      val useCase = ComputeLibReferenceUseCase(installed, RulesRepository)
      val config = ComputeLibReferenceUseCase.ReferenceConfig(true, LibReferenceOptions.NATIVE_LIBS)
      var previous = checkNotNull(useCase.buildIndex(config) {})
      suspend fun verify(vararg names: String) {
        val revision = source.applicationRevision.value
        source.getApplicationMap(forceUpdate = true)
        assertEquals(revision + 1, source.applicationRevision.value)
        val next = useCase.refreshIndex(previous, config, revision + 1) {}
        val full = checkNotNull(useCase.buildIndex(config) {})
        fun members(index: ComputeLibReferenceUseCase.ReferenceIndex) = index.snapshotReferences().associate {
          it.name to it.packageNames.toList()
        }
        assertEquals(members(full), members(next))
        assertEquals(full.failures, next.failures)
        assertEquals(names.toSet(), members(next).filterValues { target.packageName in it }.keys)
        previous = next
      }
      fixture.writeApk("split_feature.apk", "libsplit.so")
      verify("libbase.so", "libsplit.so")
      shell("printf sample > ${fixture.directory}/libextracted.so")
      verify("libextracted.so")
      shell("rm -f ${fixture.directory}/libextracted.so")
      verify("libbase.so", "libsplit.so")
      shell("rm -f ${fixture.directory}/split_feature.apk")
      verify("libbase.so")
    } finally {
      fixture.close()
    }
  }

  private inner class ReferenceFixture : InstalledAppRepository by GlobalContext.get().get<InstalledAppRepository>() {
    val directory = "/data/local/tmp/lc-frozen-reference-${SystemClock.uptimeMillis()}"
    val info = PackageInfo().apply {
      packageName = "test.reference"
      longVersionCode = 1
      applicationInfo = ApplicationInfo().apply {
        sourceDir = "$directory/base.apk"
        enabled = false
      }
    }
    var scans = 0
    override val applicationRevision = MutableStateFlow(0L)

    init {
      shell("mkdir $directory")
    }

    override fun getApplicationList(forceUpdate: Boolean) = listOf(info).also { scans++ }
    override fun getApplicationMap(forceUpdate: Boolean) = mapOf(info.packageName to info)
    override fun getPackageInfo(packageName: String, flags: Int, resolveFrozenArchiveInfo: Boolean) = info.takeIf { it.packageName == packageName }

    fun writeApk(file: String, library: String, owner: String = info.packageName) {
      val ns = "http://schemas.android.com/apk/res/android"
      val writer = AxmlWriter()
      writer.ns("android", ns, 1)
      val manifest = writer.child(null, "manifest")
      manifest.attr(null, "package", -1, owner, Res_value.newStringValue(owner))
      manifest.attr(ns, "versionCode", android.R.attr.versionCode, null, Res_value(Res_value.TYPE_INT_DEC, 1, null, null))
      if (file != "base.apk") manifest.attr(null, "split", -1, "feature", Res_value.newStringValue("feature"))
      val app = manifest.child(null, "application")
      val receiver = app.child(null, "receiver")
      receiver.attr(ns, "name", android.R.attr.name, null, Res_value.newStringValue(".Receiver"))
      val filter = receiver.child(null, "intent-filter")
      val action = filter.child(null, "action")
      action.attr(ns, "name", android.R.attr.name, "test.RECOVERED", Res_value.newStringValue("test.RECOVERED"))
      action.end()
      filter.end()
      receiver.end()
      app.end()
      manifest.end()
      writer.end()
      val bytes = ByteArrayOutputStream()
      ZipOutputStream(bytes).use { zip ->
        zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
        zip.write(writer.toByteArray())
        zip.closeEntry()
        zip.putNextEntry(ZipEntry("lib/${Build.SUPPORTED_ABIS.first()}/$library"))
        zip.write("fixture".toByteArray())
        zip.closeEntry()
      }
      val encoded = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
      shell("printf '%s' '$encoded' | base64 -d > $directory/$file")
    }

    fun close() {
      shell("rm -f $directory/base.apk $directory/split_feature.apk $directory/libextracted.so; rmdir $directory")
    }
  }

  @Test
  @SdkSuppress(minSdkVersion = 31)
  fun referenceAppsKeepCompanionValidatedLibraries() = runBlocking {
    val directory = "/data/local/tmp/lc-native-reference-${SystemClock.uptimeMillis()}"
    val libraries = mapOf(
      "flutter" to listOf("libapp.so", "libflutter.so"),
      "unity" to listOf("libmain.so", "libunity.so"),
      "unrelated" to listOf("libapp.so", "libmain.so"),
      "missing" to listOf("libexample.so")
    )
    val installed = GlobalContext.get().get<InstalledAppRepository>()
    val repository = object : InstalledAppRepository by installed {
      override fun getPackageInfo(packageName: String, flags: Int, resolveFrozenArchiveInfo: Boolean): PackageInfo = PackageInfo().apply {
        this.packageName = packageName
        longVersionCode = 1
        applicationInfo = ApplicationInfo().apply { nativeLibraryDir = "$directory/${packageName.substringAfterLast('.')}" }
      }
    }
    val items = libraries.keys.map { LCItem("test.reference.$it", it, "1", 1, 0, 0, false, ARMV8.toShort(), 0, 24, 0) }
    try {
      libraries.forEach { (name, libs) ->
        shell("mkdir -p $directory/$name")
        libs.forEach { shell("touch $directory/$name/$it") }
      }
      val useCase = GetLibReferenceAppsUseCase(repository, RulesRepository)
      val stale = items.map { it.copy(versionCode = 2) }
      assertTrue(useCase(GetLibReferenceAppsUseCase.Request(stale, "libapp.so", NATIVE, true)).items.isEmpty())
      for ((name, expected) in mapOf("libapp.so" to "flutter", "libflutter.so" to "flutter", "libmain.so" to "unity")) {
        val result = useCase(GetLibReferenceAppsUseCase.Request(items, name, NATIVE, true))
        assertEquals(name, listOf("test.reference.$expected"), result.items.map { it.packageName })
      }
    } finally {
      libraries.forEach { (name, libs) ->
        libs.forEach { shell("rm -f $directory/$name/$it") }
        shell("rmdir $directory/$name")
      }
      shell("rmdir $directory")
    }
  }

  @Test
  fun installedSnapshotDirectoriesMatchFullZipReads() {
    val targets = GlobalContext.get().get<InstalledAppRepository>().getApplicationList()
    assertTrue(targets.size > 50)
    for (target in targets) {
      val expected = mutableMapOf<String, List<ZipEntry>>()
      val actual = mutableMapOf<String, List<ZipEntry>>()
      assertEquals(target.packageName, DexStatsCollector.collect(target, expected), DexStatsCollector.collectInstalled(target, actual))
      fun libraries(entries: Map<String, List<ZipEntry>>) = entries.mapValues { (_, libs) -> libs.map { it.name to it.size } }
      assertEquals(target.packageName, libraries(expected), libraries(actual))
    }
    InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("stream", "Snapshot APK parity: ${targets.size} packages\n") })
  }

  @Test
  fun installedAppsMatchOriginalReader() {
    val targets = GlobalContext.get().get<InstalledAppRepository>().getApplicationList()
    assertTrue(targets.size > 50)
    for (target in targets) {
      assertEquals(target.packageName, BaselineNativeLibReader.getNativeDirLibs(target), NativeLibraryAnalyzer.getNativeDirLibs(target))
    }
    InstrumentationRegistry.getInstrumentation().sendStatus(
      0,
      Bundle().apply {
        putString("stream", "NATIVE_EQUIVALENCE ${targets.size} packages\n")
      }
    )
  }

  @Test
  @SdkSuppress(minSdkVersion = 31)
  fun archiveFixturesMatchOriginalReaderAndCancellationPropagates() {
    val directory = "/data/local/tmp/lc-native-reuse-${SystemClock.uptimeMillis()}"
    val fixtures = mapOf(
      "base.apk" to archive("lib/arm64-v8a/libfixture.so", "lib/arm64-v8a/sub/libfixture.so", "lib/armeabi-v7a/libother.so", "assets/libignored.so"),
      // A STORED entry with bit 3 set has its sizes after the ELF payload.
      "descriptor.apk" to InstrumentationRegistry.getInstrumentation().context.assets.open("native-stored-descriptor.zip").use { it.readBytes() },
      "empty.apk" to archive("classes.dex"),
      "assets.apk" to archive("assets/libignored.so"),
      "corrupt.apk" to "corrupt archive".toByteArray(),
      "split_config.arm64-v8a.apk" to archive("lib/arm64-v8a/libsplit.so")
    )
    shell("mkdir -p $directory")
    try {
      for ((name, bytes) in fixtures) {
        val encoded = Base64.encodeToString(bytes, Base64.NO_WRAP)
        shell("printf '%s' '$encoded' | base64 -d > $directory/$name")
      }
      assertTrue(File("$directory/base.apk").isFile)
      for (base in listOf("base.apk", "descriptor.apk", "empty.apk", "assets.apk", "corrupt.apk", "missing.apk")) {
        for (split in listOf(false, true)) {
          val target = PackageInfo().apply {
            packageName = "test.native"
            applicationInfo = ApplicationInfo().apply {
              sourceDir = "$directory/$base"
              if (split) splitSourceDirs = arrayOf("$directory/split_config.arm64-v8a.apk")
            }
          }
          val nativeEntries = mutableMapOf<String, List<ZipEntry>>()
          val stats = DexStatsCollector.collect(target, nativeEntries)
          assertEquals(DexStatsCollector.collect(target), stats)
          val abi = NativeLibraryAnalyzer.getAbi(target)
          val expectedSnapshot = abi to NativeLibraryAnalyzer.getNativeDirLibs(target, abi)
          assertEquals("$base split=$split snapshot", expectedSnapshot, NativeLibraryAnalyzer.snapshotNativeInfo(target, null, nativeEntries))
          val expected = BaselineNativeLibReader.getNativeDirLibs(target)
          assertEquals("$base split=$split", expected, NativeLibraryAnalyzer.getNativeDirLibs(target))
          var incomplete = false
          val evidence = NativeLibraryAnalyzer.readNativeDirLibs(target, {}) { incomplete = true }
          assertEquals("$base split=$split evidence", expected, evidence)
          assertEquals("$base split=$split completeness", base == "corrupt.apk" || base == "missing.apk", incomplete)
          if (base == "descriptor.apk" && !split) {
            val item = NativeLibraryAnalyzer.getSourceLibs(target, parseElf = false, parseElfForAbi = ARMV8)
              .getValue("arm64-v8a").single()
            assertEquals("libfixture.so", item.name)
            assertEquals(64L, item.size)
            assertEquals(ET_DYN, item.elfInfo.elfType)
          }
          if (base == "base.apk") assertEquals(listOfNotNull("libfixture.so", "libsplit.so".takeIf { split }), expected.map { it.name })
          if (base == "empty.apk" && split) assertEquals(listOf("libsplit.so"), expected.map { it.name })
          for (parseElf in listOf(false, true)) {
            assertEquals(
              "$base split=$split explicit ABI parseElf=$parseElf",
              BaselineNativeLibReader.getNativeDirLibs(target, ARMV8, parseElf),
              NativeLibraryAnalyzer.getNativeDirLibs(target, ARMV8, parseElf)
            )
          }
        }
      }
      val target = PackageInfo().apply {
        packageName = "test.native"
        applicationInfo = ApplicationInfo().apply { sourceDir = "$directory/base.apk" }
      }
      for (broken in listOf("corrupt.apk", "missing.apk")) {
        target.applicationInfo!!.splitSourceDirs = arrayOf("$directory/$broken")
        var incomplete = false
        val partial = NativeLibraryAnalyzer.readNativeDirLibs(target, {}) { incomplete = true }
        assertTrue(broken, incomplete)
        assertEquals(listOf("libfixture.so"), partial.map { it.name })
      }
      target.applicationInfo!!.splitSourceDirs = null
      var checks = 0
      runCatching {
        NativeLibraryAnalyzer.readNativeDirLibs(target, checkCancelled = {
          checks++
          if (checks == 3) throw CancellationException("stop archive scan")
        }) { throw AssertionError("Cancellation is not a partial result") }
        throw AssertionError("Cancellation must propagate")
      }.getOrElse { failure ->
        if (failure !is CancellationException) throw failure
        assertEquals(3, checks)
      }
    } finally {
      shell("rm -f " + fixtures.keys.joinToString(" ") { "$directory/$it" })
      shell("rmdir $directory")
    }
  }

  @Test
  @SdkSuppress(minSdkVersion = 31)
  fun mergesBaseAndFeatureSplitLibraries() {
    val directory = "/data/local/tmp/lc-native-splits-${SystemClock.uptimeMillis()}"
    val fixtures = mapOf(
      "base.apk" to archive("lib/arm64-v8a/libapp.so"),
      "empty.apk" to archive("assets/empty"),
      "split_preload.apk" to archive("lib/arm64-v8a/libflutter.so", "lib/armeabi-v7a/libother.so")
    )
    shell("mkdir -p $directory")
    try {
      fixtures.forEach { (name, bytes) ->
        val encoded = Base64.encodeToString(bytes, Base64.NO_WRAP)
        shell("printf '%s' '$encoded' | base64 -d > $directory/$name")
      }
      val target = PackageInfo().apply {
        packageName = "test.native.splits"
        applicationInfo = ApplicationInfo().apply {
          sourceDir = "$directory/base.apk"
          splitSourceDirs = arrayOf("$directory/split_preload.apk")
        }
      }
      for (parseElf in listOf(false, true)) {
        for (abi in listOf(null, ARMV8)) {
          val result = NativeLibraryAnalyzer.getSourceLibs(target, specifiedAbi = abi, parseElf = parseElf)
          assertEquals(setOf("libapp.so", "libflutter.so"), result["arm64-v8a"].orEmpty().map { it.name }.toSet())
          assertEquals(abi == null, "armeabi-v7a" in result)
        }
      }
      assertEquals(setOf("libapp.so", "libflutter.so"), NativeLibraryAnalyzer.getNativeDirLibs(target).map { it.name }.toSet())
      // No base ABI and no split_config.* file name: the feature contents decide.
      val primary = ApplicationInfo::class.java.getDeclaredField("primaryCpuAbi").apply { isAccessible = true }
      val application = requireNotNull(target.applicationInfo).apply {
        sourceDir = "$directory/empty.apk"
        enabled = true
        uid = 12345
        flags = ApplicationInfo.FLAG_INSTALLED
      }
      primary.set(application, "arm64-v8a")
      val featureOnly = NativeLibraryAnalyzer.readNativeDirLibs(target, {}, listOf("$directory/split_preload.apk")) {
        throw AssertionError("both APKs are readable")
      }
      assertTrue(featureOnly.any { it.name == "libflutter.so" })
      val installedAbi = NativeLibraryAnalyzer.getAbi(target)
      val discovered = NativeLibraryAnalyzer.getAbiSet(File(application.sourceDir), target, isApk = false, ignoreArch = true)
      val detailAbi = NativeLibraryAnalyzer.getAbi(target, abiSet = discovered)
      val resolver = DetailContentResolver(
        InstrumentationRegistry.getInstrumentation().targetContext,
        GlobalContext.get().get(),
        GlobalContext.get().get(),
        RulesRepository
      )
      val detail = resolver.getNativeLibraries(target, null, false, false, detailAbi)
      assertEquals("installed ABI", ARMV8, installedAbi)
      assertEquals("detail ABI", installedAbi, detailAbi)
      assertTrue("feature library must be visible in details", detail.itemsByAbi["arm64-v8a"].orEmpty().any { it.name == "libflutter.so" })
      assertTrue(NativeLibraryAnalyzer.readNativeDirLibs(target, {}, emptyList()) {}.isEmpty())

      // Same paths, sizes and timestamps. Only the installation identity and primary ABI change.
      val evidence = NativeReferenceEvidence()
      val arm64 = Any()
      val arm32 = Any()
      assertEquals(false, evidence.read(target, "libother.so", RulesRepository, arm64) {})
      primary.set(application, "armeabi-v7a")
      assertEquals(true, evidence.read(target, "libother.so", RulesRepository, arm32) {})
    } finally {
      shell("rm -f " + fixtures.keys.joinToString(" ") { "$directory/$it" })
      shell("rmdir $directory")
    }
  }

  @Test
  @SdkSuppress(minSdkVersion = 31)
  fun mixedAbiSelectionDoesNotDependOnCollectingLibraryNames() {
    withInstalledSplits(archive("lib/armeabi-v7a/libbase.so"), listOf(archive("lib/arm64-v8a/libfeature.so"))) { info, base, splits ->
      val abis = NativeLibraryAnalyzer.getAbiSet(base, info, ignoreArch = true)
      assertEquals(setOf(ARMV7, ARMV8), abis)
      assertEquals(setOf(ARMV7), NativeLibraryAnalyzer.getAbiSet(base, info, ignoreArch = true, archiveSplits = emptyList()))
      val primary = ApplicationInfo::class.java.getDeclaredField("primaryCpuAbi").apply { isAccessible = true }
      for ((abi, library) in listOf("arm64-v8a" to "libfeature.so", "armeabi-v7a" to "libbase.so")) {
        primary.set(info.applicationInfo, abi)
        val selected = NativeLibraryAnalyzer.getAbi(info, abiSet = abis)
        val names = NativeLibraryAnalyzer.readNativeDirLibs(info, {}, splits) { throw AssertionError("complete fixture") }
        assertEquals(listOf(library), names.map { it.name })
        assertEquals(selected, NativeLibraryAnalyzer.snapshotNativeInfo(info, null, emptyMap()).first)
      }
    }
  }

  @Test
  @SdkSuppress(minSdkVersion = 31)
  fun unreadableOnlySplitIsRetryableUntilRepaired() {
    withInstalledSplits(archive("classes.dex"), listOf("bad zip".toByteArray())) { info, base, splits ->
      val abis = NativeLibraryAnalyzer.getAbiSet(base, info, ignoreArch = true)
      assertEquals(setOf(ERROR), abis)
      val abi = NativeLibraryAnalyzer.getAbi(info, abiSet = abis)
      assertEquals(ERROR, abi)
      val state = DetailPackageState(DetailAnalysisTarget.Installed(info.packageName)).apply { packageInfo = info }
      val features = DetailFeatureState()
      val loader = GlobalContext.get().get<DetailContentLoader>()
      fun read() = runBlocking {
        coroutineScope { loader.initSoAnalysisData(this, features, state) }
        checkNotNull(loader.contentState.nativeLibraries.value)
      }
      runBlocking { features.emitAbiBundle(AppDetailAbi(abi, abis)) }
      assertFalse(read().complete)
      val arch = Build.SUPPORTED_ABIS.first()
      val encoded = Base64.encodeToString(archive("lib/$arch/librepaired.so"), Base64.NO_WRAP)
      shell("printf '%s' '$encoded' | base64 -d > ${splits.single()}")
      val repaired = read()
      assertTrue(repaired.complete)
      assertEquals("librepaired.so", repaired.itemsByAbi.getValue(arch).single().name)
      assertEquals(NativeLibraryAnalyzer.STRING_ABI_MAP.getValue(arch), features.abiBundleStateFlow.value?.abi)
      assertEquals(setOf(NO_LIBS), NativeLibraryAnalyzer.getAbiSet(base, info, ignoreArch = true, archiveSplits = emptyList()))
    }
  }

  @Test
  @SdkSuppress(minSdkVersion = 31)
  fun frozenSnapshotRetainsIncompleteSelectionWithIndexedBase() {
    withInstalledSplits(archive("classes.dex"), listOf("bad zip".toByteArray())) { info, base, _ ->
      info.applicationInfo!!.enabled = false
      val index = mapOf(base.path to emptyList<ZipEntry>())
      assertEquals(ERROR, NativeLibraryAnalyzer.getAbi(info))
      assertEquals(ERROR, NativeLibraryAnalyzer.snapshotNativeInfo(info, null, index).first)
      assertEquals(NO_LIBS, NativeLibraryAnalyzer.snapshotNativeInfo(info, null, index, emptyList()).first)
    }
  }

  @Test
  @SdkSuppress(minSdkVersion = 31)
  fun cancellationStopsBeforeOpeningAnotherBrokenSplit() {
    withInstalledSplits(archive("classes.dex"), List(3) { "bad zip".toByteArray() }) { info, _, splits ->
      var failures = 0
      val scan = runCatching {
        NativeLibraryAnalyzer.readNativeDirLibs(info, { if (failures > 0) throw CancellationException() }, splits) { failures++ }
      }
      assertTrue(scan.exceptionOrNull() is CancellationException)
      assertEquals(1, failures)
    }
  }

  private fun withInstalledSplits(base: ByteArray, features: List<ByteArray>, test: (PackageInfo, File, List<String>) -> Unit) {
    val directory = "/data/local/tmp/lc-abi-${SystemClock.uptimeMillis()}"
    val paths = features.indices.map { "$directory/split_feature$it.apk" }
    val apk = "$directory/base.apk"
    shell("mkdir $directory")
    try {
      for ((path, bytes) in (paths + apk).zip(features + listOf(base))) {
        val encoded = Base64.encodeToString(bytes, Base64.NO_WRAP)
        shell("printf '%s' '$encoded' | base64 -d > $path")
      }
      val info = PackageInfo().apply {
        packageName = "test.native.abi"
        applicationInfo = ApplicationInfo().apply {
          sourceDir = apk
          splitSourceDirs = paths.toTypedArray()
          enabled = true
          uid = 12345
          flags = ApplicationInfo.FLAG_INSTALLED
        }
      }
      test(info, File(apk), paths)
    } finally {
      shell("rm -f $apk ${paths.joinToString(" ")}")
      shell("rmdir $directory")
    }
  }

  @Test
  fun installedDingdingDetailIncludesFlutter() = runBlocking {
    val repository = GlobalContext.get().get<InstalledAppRepository>()
    val target = repository.getPackageInfo("com.alibaba.android.rimet")
    org.junit.Assume.assumeNotNull(target)
    val resolver = DetailContentResolver(
      InstrumentationRegistry.getInstrumentation().targetContext,
      GlobalContext.get().get(),
      repository,
      RulesRepository
    )
    val items = resolver.getNativeLibraries(target!!, null, false, false, ARMV8).itemsByAbi["arm64-v8a"].orEmpty()
    assertTrue(items.any { it.name == "libflutter.so" })
    val chips = resolver.buildChipList(AnalysisSource.Installed(target), null, "arm64-v8a", items, false)
    assertEquals("Flutter", chips.single { it.item.name == "libapp.so" }.rule?.label)
  }

  @Test
  fun measureDingdingNativeReaders() {
    val target = GlobalContext.get().get<InstalledAppRepository>().getPackageInfo("com.alibaba.android.rimet")!!
    val readers = linkedMapOf<String, () -> Any>(
      "source-list" to { NativeLibraryAnalyzer.getSourceLibs(target, parseElf = false) },
      "source-selected-elf" to { NativeLibraryAnalyzer.getSourceLibs(target, parseElf = false, parseElfForAbi = ARMV8) },
      "source-explicit-elf" to { NativeLibraryAnalyzer.getSourceLibs(target, specifiedAbi = ARMV8, parseElf = true) },
      "statistics-native-dir" to { NativeLibraryAnalyzer.getNativeDirLibs(target) }
    )
    readers.forEach { (name, read) ->
      repeat(3) { read() }
      val times = List(15) {
        val start = SystemClock.elapsedRealtimeNanos()
        read()
        (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0
      }.sorted()
      println("NATIVE_TIMING $name median=${times[7]} min=${times.first()} max=${times.last()}")
    }
  }

  private fun archive(vararg entries: String): ByteArray = ByteArrayOutputStream().use { bytes ->
    ZipOutputStream(bytes).use { zip ->
      for (name in entries) {
        zip.putNextEntry(ZipEntry(name))
        zip.write("fixture".toByteArray())
        zip.closeEntry()
      }
    }
    bytes.toByteArray()
  }

  private fun shell(command: String) {
    val descriptors = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommandRw("sh")
    ParcelFileDescriptor.AutoCloseOutputStream(descriptors[1]).use {
      it.write("set -e\n$command\necho LC_FIXTURE_OK\n".toByteArray())
    }
    val output = ParcelFileDescriptor.AutoCloseInputStream(descriptors[0]).use { it.readBytes().decodeToString() }
    assertTrue("Fixture shell command failed: $output", output.trim().endsWith("LC_FIXTURE_OK"))
  }
}
