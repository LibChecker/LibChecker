package com.absinthe.libchecker.domain.app.detail.presentation

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.annotation.ACTION_IN_RULES
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.annotation.STATIC
import com.absinthe.libchecker.constant.Constants.ARMV8
import com.absinthe.libchecker.database.RulesRepository
import com.absinthe.libchecker.database.entity.Features
import com.absinthe.libchecker.domain.app.detail.abi.AppDetailAbi
import com.absinthe.libchecker.domain.app.detail.content.AppDetailComponents
import com.absinthe.libchecker.domain.app.detail.content.DetailContentResolver
import com.absinthe.libchecker.domain.app.detail.model.LibStringItem
import com.absinthe.libchecker.domain.app.detail.model.LibStringItemChip
import com.absinthe.libchecker.domain.app.detail.model.StatefulComponent
import com.absinthe.libchecker.domain.app.detail.presentation.content.DetailContentLoader
import com.absinthe.libchecker.domain.app.detail.presentation.content.SdkGroupingSource
import com.absinthe.libchecker.domain.app.model.VersionedFeature
import com.absinthe.libchecker.domain.app.repository.AppDetailSettingsRepository
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import com.absinthe.rulesbundle.Rule
import java.util.concurrent.atomic.AtomicInteger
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
    override suspend fun getRule(name: String, type: Int, regex: Boolean): Rule? {
      val hit = when (version.value) {
        2 -> type == SERVICE && regex && name == "sdk.Service"
        3 -> type == ACTION_IN_RULES && !regex && name == "sdk.ACTION"
        else -> false
      }
      return if (hit) Rule(name, type, "SDK " + language.value, 42, null, null, false) else null
    }
  }
  private val resolver = DetailContentResolver(InstrumentationRegistry.getInstrumentation().targetContext, koin.get(), koin.get(), catalog)

  @Test fun groupingRetriesAfterReturningToDegradedPage() = runBlocking {
    val session = DetailAnalysisSession(this, 1, null)
    val loader = DetailContentLoader(resolver, koin.get())
    val preferences = object : AppDetailSettingsRepository by koin.get<AppDetailSettingsRepository>() {
      override val sortMode = MODE_SORT_BY_SDK
    }
    val tabs = DetailTabsStateHolder(session, loader, DetailFilterController(preferences), settings)
    val calls = AtomicInteger()
    val transient = object : RuleCatalog by catalog {
      override suspend fun alternateLabels(rules: Set<Rule>): Map<Rule, String> {
        if (calls.incrementAndGet() == 1) error("Catalog temporarily unavailable")
        return rules.associateWith { "Alternate" }
      }
    }
    val rows = listOf("sdk.One", "sdk.Two").map {
      LibStringItemChip(LibStringItem(it), Rule(it, SERVICE, "SDK", 42, null, null, false))
    }
    try {
      loader.contentState.componentsMap[SERVICE]!!.value = rows
      loader.componentGroups.value = SdkGroupingSource(transient, mapOf(SERVICE to rows))
      suspend fun visit() = withTimeout(5000) { tabs.page(SERVICE, false, tabs.session).first { it.ready } }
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
      override suspend fun getRule(name: String, type: Int, regex: Boolean): Rule? {
        if (type != ACTION_IN_RULES || name != Intent.ACTION_MAIN) return null
        return Rule(name, type, "Launcher", 42, null, null, false)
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
    val session = DetailAnalysisSession(this, 1, DetailAnalysisTarget.Archive("source"))
    val loader = DetailContentLoader(resolver, koin.get())
    val tabs = DetailTabsStateHolder(session, loader, koin.get(), settings)
    try {
      session.packageState.packageInfo = PackageInfo().apply { packageName = "owner" }
      loader.contentState.emitNativeLibTabs(emptyMap())
      loader.contentState.permissionsItems.value = emptyList()
      tabs.bind("owner", listOf(SERVICE, ACTIVITY), harmony = false)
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
    val session = DetailAnalysisSession(this, 1, DetailAnalysisTarget.Archive("source"))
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
      tabs.bind(info.packageName, listOf(SERVICE), harmony = false)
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
