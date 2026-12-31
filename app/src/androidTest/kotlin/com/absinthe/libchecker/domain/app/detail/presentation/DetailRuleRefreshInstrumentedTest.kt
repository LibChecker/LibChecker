package com.absinthe.libchecker.domain.app.detail.presentation

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.annotation.ACTION_IN_RULES
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.ET_DYN
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.annotation.STATIC
import com.absinthe.libchecker.constant.Constants.ARMV8
import com.absinthe.libchecker.constant.Constants.ARMV8_STRING
import com.absinthe.libchecker.database.RulesRepository
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.app.detail.abi.AppDetailAbi
import com.absinthe.libchecker.domain.app.detail.content.AppDetailComponents
import com.absinthe.libchecker.domain.app.detail.content.DetailContentResolver
import com.absinthe.libchecker.domain.app.detail.content.NativeSdkScan
import com.absinthe.libchecker.domain.app.detail.model.LibStringItem
import com.absinthe.libchecker.domain.app.detail.model.LibStringItemChip
import com.absinthe.libchecker.domain.app.detail.model.StatefulComponent
import com.absinthe.libchecker.domain.app.detail.presentation.content.DetailContentLoader
import com.absinthe.libchecker.domain.app.detail.presentation.content.SdkGroupingSource
import com.absinthe.libchecker.domain.app.feature.Features
import com.absinthe.libchecker.domain.app.model.VersionedFeature
import com.absinthe.libchecker.domain.app.repository.AppDetailSettingsRepository
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.rules.AndroidRuleIcon
import com.absinthe.libchecker.domain.rules.NativeRuleEvidence
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.domain.rules.RuleInfo
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import com.absinthe.libchecker.utils.elf.ElfInfo
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.uuid.Uuid
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class DetailRuleRefreshInstrumentedTest {
  private val koin = GlobalContext.get()
  private val version = MutableStateFlow<Int?>(1)
  private val language = MutableStateFlow("en")
  private val settings = object : RuleSettingsRepository by koin.get<RuleSettingsRepository>() {
    override val activeRuleVersion = version
    override val ruleLanguage = language
    override var preferredRuleLanguage = "en"
  }
  private val catalog = object : RuleCatalog by RulesRepository {
    override suspend fun getRule(name: String, type: Int, regex: Boolean): RuleInfo? {
      val hit = when (version.value) {
        2 -> type == SERVICE && regex && name == "sdk.Service"
        3 -> type == ACTION_IN_RULES && !regex && name == "sdk.ACTION"
        else -> false
      }
      return if (hit) RuleInfo(name, type, "SDK " + language.value, AndroidRuleIcon(42, false)) else null
    }
  }
  private val resolver = DetailContentResolver(InstrumentationRegistry.getInstrumentation().targetContext, koin.get(), koin.get(), catalog)

  @SdkSuppress(minSdkVersion = 31)
  @Test
  fun oversizedCompressedLibraryOnlyRemembersTheLimitForThisRevision() = runBlocking {
    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    val file = File("/data/local/tmp/lc-sdk-${Uuid.random()}.apk")
    val name = "libunknown.so"
    val path = "lib/$ARMV8_STRING/$name"
    val size = 4 * 1024 * 1024 + 1
    val known = "libknown.so"
    val knownPath = "lib/$ARMV8_STRING/$known"
    val header = byteArrayOf(127, 69, 76, 70, 2, 1, 1).copyOf(64).apply { this[16] = 3 }
    val bytes = ByteArrayOutputStream()
    ZipOutputStream(bytes).use { zip ->
      zip.putNextEntry(ZipEntry(knownPath))
      zip.write(header)
      zip.putNextEntry(ZipEntry(path))
      zip.write(header.copyOf(size))
    }
    try {
      val (output, input) = automation.executeShellCommandRw("tee ${file.path}")
      ParcelFileDescriptor.AutoCloseInputStream(output).use { echo ->
        ParcelFileDescriptor.AutoCloseOutputStream(input).use { bytes.writeTo(it) }
        assertEquals(bytes.size(), echo.readBytes().size)
      }
      ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("chmod 644 ${file.path}")).use { assertEquals(-1, it.read()) }
      val info = PackageInfo().apply {
        packageName = "example.owner"
        applicationInfo = ApplicationInfo().apply { sourceDir = file.path }
      }
      val rows = listOf(
        LibStringItemChip(LibStringItem(name, size.toLong(), path, file.name, ElfInfo(ET_DYN)), null),
        LibStringItemChip(LibStringItem(known, header.size.toLong(), knownPath, file.name, ElfInfo(ET_DYN)), RuleInfo(known, NATIVE, "Test", AndroidRuleIcon(1, false)))
      )
      val localCatalog = object : RuleCatalog by catalog {
        override suspend fun alternateLabels(rules: Set<RuleInfo>) = rules.associateWith { it.label }
      }
      val localResolver = DetailContentResolver(InstrumentationRegistry.getInstrumentation().targetContext, koin.get(), koin.get(), localCatalog)
      val source = AnalysisSource.Archive(info)
      val revision = source.resolveApks({}).revision
      val grouping = DetailContentLoader(localResolver, koin.get()).nativeGrouping(source, ARMV8_STRING, rows, true, revision)
      val first = requireNotNull(grouping.resolve(NATIVE, rows))
      assertEquals(false, first.complete)
      assertEquals(rows, first.rows.getValue(NATIVE))
      assertSame(first, grouping.resolve(NATIVE, rows))
      ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("touch -t 202001010000 ${file.path}")).use { assertEquals(-1, it.read()) }
      assertEquals(false, first === grouping.resolve(NATIVE, rows))
    } finally {
      ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("rm -f ${file.path}")).use { assertEquals(-1, it.read()) }
    }
  }

  @Test fun changedArchiveCannotSupplyEvidenceToOldRows() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val info = PackageInfo().apply {
      packageName = context.packageName
      applicationInfo = ApplicationInfo(context.applicationInfo).apply { splitSourceDirs = null }
    }
    val source = AnalysisSource.Archive(info)
    val revision = source.resolveApks({}).revision
    val rows = listOf("libknown.so", "libunknown.so").mapIndexed { index, name ->
      val rule = if (index == 0) RuleInfo(name, NATIVE, "SDK", AndroidRuleIcon(1, false)) else null
      LibStringItemChip(LibStringItem(name, 100, "lib/$ARMV8_STRING/$name", File(context.applicationInfo.sourceDir).name, ElfInfo(ET_DYN)), rule)
    }
    info.lastUpdateTime++
    val scan = NativeSdkScan({}) { _, _ -> error("Must not read offsets from the new archive") }
    assertNull(scan.infer(source, ARMV8_STRING, rows, revision, { error("Must not group stale rows") }, emptySet()))
  }

  @Test fun nativeRulesRetryWhenTheSamePageIsReopened() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val calls = AtomicInteger()
    val transient = object : RuleCatalog by catalog {
      override suspend fun getNativeRules(names: Collection<String>, source: NativeRuleEvidence, onIncomplete: () -> Unit): Map<String, RuleInfo?> {
        if (calls.incrementAndGet() == 1) {
          onIncomplete()
          return emptyMap()
        }
        return names.associateWith { RuleInfo(it, NATIVE, "SDK", AndroidRuleIcon(1, false)) }
      }
    }
    val session = AndroidDetailSession(this, 1, DetailAnalysisTarget.Archive(context.applicationInfo.sourceDir))
    val loader = DetailContentLoader(DetailContentResolver(context, koin.get(), koin.get(), transient), koin.get())
    val tabs = DetailTabsStateHolder(session, loader, koin.get(), settings)
    try {
      session.packageState.packageInfo = PackageInfo().apply {
        packageName = context.packageName
        applicationInfo = ApplicationInfo(context.applicationInfo).apply { splitSourceDirs = null }
      }
      session.featureState.emitAbiBundle(AppDetailAbi(ARMV8, listOf(ARMV8)))
      loader.contentState.emitNativeLibTabs(mapOf(ARMV8_STRING to listOf(LibStringItem("libtest.so", elfInfo = ElfInfo(ET_DYN)))))
      loader.contentState.permissionsItems.value = emptyList()
      tabs.bind(listOf(NATIVE))
      withTimeout(5000) { tabs.state.first { it.selectedAbi == ARMV8_STRING } }
      suspend fun visit() = withTimeout(5000) { tabs.page(NATIVE, tabs.session).first { it.ready } }
      assertNull(visit().rows.single().rule)
      assertEquals("SDK", visit().rows.single().rule?.label)
      assertEquals(2, calls.get())
    } finally {
      session.close()
    }
  }

  @Test fun groupingRetriesAfterReturningToDegradedPage() = runBlocking {
    val session = AndroidDetailSession(this, 1, null)
    val loader = DetailContentLoader(resolver, koin.get())
    val preferences = object : AppDetailSettingsRepository by koin.get<AppDetailSettingsRepository>() {
      override val sortMode = MODE_SORT_BY_SDK
    }
    val tabs = DetailTabsStateHolder(session, loader, DetailFilterController(preferences), settings)
    val calls = AtomicInteger()
    val transient = object : RuleCatalog by catalog {
      override suspend fun alternateLabels(rules: Set<RuleInfo>): Map<RuleInfo, String> {
        if (calls.incrementAndGet() == 1) error("Catalog temporarily unavailable")
        return rules.associateWith { "Alternate" }
      }
    }
    val rows = listOf("sdk.One", "sdk.Two").map {
      LibStringItemChip(LibStringItem(it), RuleInfo(it, SERVICE, "SDK", AndroidRuleIcon(42, false)))
    }
    try {
      loader.contentState.componentsMap[SERVICE]!!.value = rows
      loader.componentGroups.value = SdkGroupingSource(transient, mapOf(SERVICE to rows))
      suspend fun visit() = withTimeout(5000) { tabs.page(SERVICE, tabs.session).first { it.ready } }
      assertEquals(rows, visit().rows)
      assertEquals(true, visit().hasGroups)
      assertEquals(true, visit().hasGroups)
      assertEquals(2, calls.get())
    } finally {
      session.close()
    }
  }

  @Test fun partialComponentsRetryOnlyUnavailableGroupsAndManifestActions() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val launcher = requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName)?.component)
    val path = context.applicationInfo.sourceDir
    val info = PackageInfo().apply {
      packageName = context.packageName
      applicationInfo = ApplicationInfo(context.applicationInfo).apply { sourceDir = "$path.missing" }
    }
    val calls = AtomicInteger()
    val serviceCalls = AtomicInteger()
    val installed = object : InstalledAppRepository by koin.get<InstalledAppRepository>() {
      override fun getPackageInfo(packageName: String, flags: Int, resolveFrozenArchiveInfo: Boolean): PackageInfo? {
        calls.incrementAndGet()
        if (flags == PackageManager.GET_SERVICES && serviceCalls.incrementAndGet() == 1) return null
        return PackageInfo().apply {
          when (flags) {
            PackageManager.GET_ACTIVITIES -> activities = arrayOf(
              ActivityInfo().apply {
                this.packageName = context.packageName
                name = launcher.className
              }
            )

            PackageManager.GET_SERVICES -> services = arrayOf(
              ServiceInfo().apply {
                this.packageName = context.packageName
                name = "sdk.Service"
              }
            )

            else -> Unit
          }
        }
      }
    }
    val rules = object : RuleCatalog by catalog {
      override suspend fun getRule(name: String, type: Int, regex: Boolean): RuleInfo? {
        if (type != ACTION_IN_RULES || name != Intent.ACTION_MAIN) return null
        return RuleInfo(name, type, "Launcher", AndroidRuleIcon(42, false))
      }
    }
    val loader = DetailContentLoader(DetailContentResolver(context, koin.get(), installed, rules), koin.get())
    val state = DetailPackageState(DetailAnalysisTarget.Installed(info.packageName)).apply { packageInfo = info }
    val groups = loader.contentState.componentsMap
    coroutineScope { loader.initComponentsData(this, state) }
    assertEquals(4, calls.get())
    assertNull(groups[ACTIVITY]!!.value!!.single().rule)
    assertEquals(0, groups[SERVICE]!!.value!!.size)
    coroutineScope { loader.refreshRules(this) }
    assertEquals("sdk.Service", groups[SERVICE]!!.value!!.single().item.name)
    assertEquals(5, calls.get())
    info.applicationInfo!!.sourceDir = path
    coroutineScope { loader.refreshRules(this) }
    assertEquals("Launcher", groups[ACTIVITY]!!.value!!.single().rule?.label)
    info.applicationInfo!!.sourceDir = "$path.missing"
    coroutineScope { loader.refreshRules(this) }
    assertEquals("Launcher", groups[ACTIVITY]!!.value!!.single().rule?.label)
    assertEquals(5, calls.get())
  }

  @Test fun lateStaticLibraryRowsRestoreTheTabWithoutChangingTheSelectedPage() = runBlocking {
    val session = AndroidDetailSession(this, 1, DetailAnalysisTarget.Archive("source"))
    val loader = DetailContentLoader(resolver, koin.get())
    val tabs = DetailTabsStateHolder(session, loader, koin.get(), settings)
    try {
      session.packageState.packageInfo = PackageInfo().apply { packageName = "owner" }
      loader.contentState.emitNativeLibTabs(emptyMap())
      loader.contentState.permissionsItems.value = emptyList()
      tabs.bind(listOf(SERVICE, ACTIVITY))
      withTimeout(5000) { tabs.state.first { it.hasStatic == false } }
      tabs.select(ACTIVITY)
      loader.contentState.staticLibItems.value = listOf(LibStringItemChip(LibStringItem("sdk"), null))
      val recovered = withTimeout(5000) { tabs.state.first { it.hasStatic == true } }
      assertEquals(listOf(SERVICE, STATIC, ACTIVITY), recovered.types)
      assertEquals(ACTIVITY, recovered.selectedType)
    } finally {
      session.close()
    }
  }

  @Test fun catalogAndLanguageRematchPreviouslyUnknownComponentsWithoutReadingThePackageAgain() = runBlocking {
    val session = AndroidDetailSession(this, 1, DetailAnalysisTarget.Archive("source"))
    val loader = DetailContentLoader(resolver, koin.get())
    val tabs = DetailTabsStateHolder(session, loader, koin.get(), settings)
    try {
      val info = PackageInfo().apply {
        packageName = "owner"
        services = arrayOf(
          ServiceInfo().apply {
            packageName = "owner"
            name = "sdk.Service"
            processName = "owner:worker"
          }
        )
      }
      session.packageState.packageInfo = info
      val abi = AppDetailAbi(ARMV8, listOf(ARMV8))
      session.featureState.emitAbiBundle(abi)
      val feature = VersionedFeature(Features.KOTLIN_USED)
      session.featureState.emitFeature(feature)
      loader.contentState.emitNativeLibTabs(emptyMap())
      loader.contentState.permissionsItems.value = emptyList()
      tabs.bind(listOf(SERVICE))
      val generation = tabs.session
      val services = tabs.content.componentsMap[SERVICE]!!
      suspend fun await(label: String?) = withTimeout(5000) {
        services.filterNotNull().first { it.single().rule?.label == label }
      }
      await(null)
      val colors = tabs.content.processesMap.value
      info.services = null
      version.value = 2
      await("SDK en")
      language.value = "zh"
      await("SDK zh")
      version.value = 3
      await(null)
      assertEquals(generation, tabs.session)
      assertEquals(colors, tabs.content.processesMap.value)
      assertSame(abi, session.featureState.abiBundleStateFlow.value)
      assertSame(feature, session.featureState.featuresFlow.value.single())
    } finally {
      session.close()
    }
  }

  @Test fun componentPriorityAndActionFallbackCanChangeInEitherDirection() = runBlocking {
    val components = AppDetailComponents(
      services = listOf(StatefulComponent("sdk.Service", processName = ""), StatefulComponent(".Local", processName = "")),
      activities = listOf(StatefulComponent(".Local", processName = "")),
      receivers = emptyList(),
      providers = emptyList(),
      actionsByComponent = mapOf((SERVICE to "sdk.Service") to setOf("sdk.ACTION"), (SERVICE to "owner.Local") to setOf("other", "sdk.ACTION"))
    )
    version.value = 2
    val direct = resolver.matchComponents(components, "owner").services
    assertEquals(SERVICE, direct.first().rule?.libType)
    assertNull(direct.last().rule)
    version.value = 3
    val fallback = resolver.matchComponents(components, "owner")
    assertEquals(listOf(ACTION_IN_RULES, ACTION_IN_RULES), fallback.services.map { it.rule?.libType })
    assertNull(fallback.activities.single().rule)
    version.value = 1
    assertEquals(listOf(null, null), resolver.matchComponents(components, "owner").services.map { it.rule })
  }
}
