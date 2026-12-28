package com.absinthe.libchecker.domain.app.detail.ui

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.descendants
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.platform.view.inspector.WindowInspectorCompat
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.PERMISSION
import com.absinthe.libchecker.domain.app.detail.feature.AppDetailFeatureAction
import com.absinthe.libchecker.domain.app.detail.model.AppDetailToolbarAction
import com.absinthe.libchecker.domain.app.detail.model.FeatureItem
import com.absinthe.libchecker.domain.app.detail.model.FeatureItemIcon
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_PACKAGE_NAME
import com.absinthe.libchecker.domain.app.detail.packageinfo.GetAppDetailPackageUseCase
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.domain.app.detail.statistics.AnalyzeAppStatisticRulesUseCase
import com.absinthe.libchecker.domain.app.detail.statistics.AppStatisticAnalysisState
import com.absinthe.libchecker.domain.app.detail.ui.adapter.AppDetailToolbarAdapter
import com.absinthe.libchecker.domain.app.detail.ui.base.BaseDetailFragment
import com.absinthe.libchecker.domain.app.detail.ui.controller.DetailFeatureController
import com.absinthe.libchecker.domain.app.detail.ui.dialog.AppStatisticAnalysisBottomSheetDialogFragment
import com.absinthe.libchecker.domain.app.detail.ui.dialog.ELFDetailDialogFragment
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticCalculationKind
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticCalculationSpec
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticComparisonOperator
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticDefinition
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticEvidence
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticIconSpec
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticPredicateSpec
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticPredicateValue
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticSource
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticTitleSpec
import com.absinthe.libchecker.domain.statistics.chart.repository.StatisticCatalogRepository
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module

@RunWith(AndroidJUnit4::class)
class DetailInstallationInstrumentedTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val name = context.packageName
  private val actual = GlobalContext.get().get<InstalledAppRepository>()
  private val loads = AtomicInteger()
  private val probes = AtomicInteger()

  @Volatile private var current = fixture(1)

  @Volatile private var probe: () -> PackageInfo = { current }
  private val installed = object : InstalledAppRepository by actual {
    override fun getPackageInfo(packageName: String, flags: Int, resolveFrozenArchiveInfo: Boolean): PackageInfo {
      check(Looper.myLooper() != Looper.getMainLooper())
      check(!resolveFrozenArchiveInfo)
      loads.incrementAndGet()
      return current
    }
  }
  private val useCase = GetAppDetailPackageUseCase(installed) {
    check(Looper.myLooper() != Looper.getMainLooper())
    probes.incrementAndGet()
    probe()
  }

  @Suppress("DEPRECATION")
  private fun fixture(installation: Long, version: Int = 1) = PackageInfo().apply {
    packageName = name
    applicationInfo = ApplicationInfo(context.applicationInfo)
    firstInstallTime = installation
    lastUpdateTime = installation + version
    versionCode = version
    versionName = "test-$version"
    requestedPermissions = arrayOf("android.permission.INTERNET")
    requestedPermissionsFlags = intArrayOf(0)
  }

  @Test fun confirmationDistinguishesUninstallFromTemporaryFailures() = runBlocking {
    probe = { throw IllegalStateException("Binder unavailable") }
    assertNull(useCase.replacementFor(current))
    probe = { throw PackageManager.NameNotFoundException(name) }
    assertEquals(GetAppDetailPackageUseCase.Result.NotFound, useCase.replacementFor(current))
    var unavailable = true
    probe = {
      if (unavailable) {
        unavailable = false
        throw PackageManager.NameNotFoundException(name)
      }
      current
    }
    assertNull(useCase.replacementFor(current))
    assertEquals(0, loads.get())
  }

  @Test fun resumedReinstallAndForegroundReplacementEachReloadOnceAndKeepPage() = withActivity { scenario ->
    val model = awaitModel(scenario) { it.rendered }
    val initial = model.analysisId
    val original = model.packageInfo
    scenario.onActivity {
      model.tabs.select(PERMISSION)
      model.filters.search("INTERNET")
    }
    scenario.moveToState(Lifecycle.State.CREATED)
    current = fixture(2)
    scenario.moveToState(Lifecycle.State.RESUMED)
    awaitModel(scenario) { it.rendered && it.packageInfo.firstInstallTime == 2L }
    scenario.onActivity { host ->
      assertEquals(initial + 1, model.analysisId)
      assertEquals(PERMISSION, model.tabs.state.value.selectedType)
      assertEquals("INTERNET", model.filters.state.value.query)
      host.broadcast(Intent.ACTION_PACKAGE_REMOVED, replacing = true)
      host.broadcast(Intent.ACTION_PACKAGE_ADDED, replacing = true)
      assertTrue(!host.isFinishing)
      current = fixture(2, version = 2)
      host.broadcast(Intent.ACTION_PACKAGE_REPLACED)
    }
    awaitModel(scenario) { it.rendered && it.packageInfo.versionName == "test-2" }
    val latest = model.packageInfo
    assertTrue(latest !== original)
    scenario.moveToState(Lifecycle.State.CREATED)
    current = fixture(2, version = 2)
    scenario.moveToState(Lifecycle.State.RESUMED)
    val complete = CountDownLatch(1)
    scenario.onActivity { host -> host.installationCheck!!.invokeOnCompletion { complete.countDown() } }
    assertTrue(complete.await(5, TimeUnit.SECONDS))
    scenario.onActivity {
      assertEquals(initial + 2, model.analysisId)
      assertEquals(3, loads.get())
      assertSame(latest, model.packageInfo)
      assertEquals(PERMISSION, model.tabs.state.value.selectedType)
      assertEquals("INTERNET", model.filters.state.value.query)
    }
  }

  @Test fun replacementDismissesOldAnalysisSheet() = withOnlineRule { scenario ->
    val sheet = AppStatisticAnalysisBottomSheetDialogFragment()
    scenario.onActivity { host ->
      sheet.showNow(host.supportFragmentManager, sheet.javaClass.name)
    }
    awaitModel(scenario) { it.appStatisticAnalysisState.value is AppStatisticAnalysisState.Results }
    scenario.onActivity { host ->
      assertTrue(sheet.dialog?.isShowing == true)
      current = fixture(1, version = 2)
      host.broadcast(Intent.ACTION_PACKAGE_REPLACED)
    }
    awaitModel(scenario) { it.rendered && it.packageInfo === current }
    scenario.onActivity { host ->
      host.supportFragmentManager.executePendingTransactions()
      assertFalse("Old installation still owns the analysis sheet", sheet.isAdded)
    }
  }

  @Test fun replacementDismissesTheOutgoingTabsElfSheet() = withActivity { scenario ->
    awaitDetail(scenario) { host, model ->
      model.rendered && host.supportFragmentManager.fragments.any { it is BaseDetailFragment<*> && it.isResumed }
    }
    // A stale library name simulates an ELF sheet whose old read can no longer finish.
    val sheet = ELFDetailDialogFragment.newInstance(name, "libold.so", R.drawable.ic_chart)
    scenario.onActivity { host ->
      val page = host.supportFragmentManager.fragments.filterIsInstance<BaseDetailFragment<*>>().first { it.isResumed }
      sheet.show(page.childFragmentManager, sheet.javaClass.name)
      page.childFragmentManager.executePendingTransactions()
      assertTrue(sheet.dialog?.isShowing == true)
      current = fixture(1, version = 2)
      host.broadcast(Intent.ACTION_PACKAGE_REPLACED)
    }
    awaitDetail(scenario) { _, model ->
      model.rendered && model.packageInfo === current && !sheet.isAdded && !ELFDetailDialogFragment.isShowing
    }
    scenario.onActivity {
      assertFalse(sheet.isAdded)
      assertFalse(ELFDetailDialogFragment.isShowing)
    }
  }

  @Test fun replacementClosesFeatureVersionsAndIconsButNotOtherWindows() = withActivity { scenario ->
    val model = awaitModel(scenario) { it.rendered }
    val version = "fixture-1.2.3"
    val iconTitle = context.getString(R.string.dialog_themed_and_alternative_app_icons)
    val items = listOf(
      FeatureItem(R.string.agp, FeatureItemIcon.Resource(R.drawable.ic_gradle), AppDetailFeatureAction.Agp(version)),
      FeatureItem(R.string.dialog_themed_and_alternative_app_icons, FeatureItemIcon.Drawables(listOf(ColorDrawable(-1))), AppDetailFeatureAction.AppIcons(false))
    )
    fun featureWindow(label: String) = WindowInspectorCompat.getGlobalWindowViews().filterIsInstance<ViewGroup>().firstOrNull { root ->
      root.descendants.filterIsInstance<TextView>().any { it.isShown && label in it.text }
    }
    for ((index, item) in items.withIndex()) {
      val label = if (index == 0) version else iconTitle
      lateinit var control: AlertDialog
      scenario.onActivity { host ->
        control = AlertDialog.Builder(host).setMessage("Independent").show()
        DetailFeatureController(host, model, { model.packageInfo }, { false }, { emptyList() }, { emptyList() }).onItemClick(item)
      }
      try {
        awaitDetail(scenario) { _, _ -> featureWindow(label) != null }
        scenario.onActivity { host ->
          assertTrue("Feature dialog did not open: $label", featureWindow(label) != null)
          current = fixture(1, version = index + 2)
          host.broadcast(Intent.ACTION_PACKAGE_REPLACED)
        }
        awaitDetail(scenario) { _, model ->
          model.rendered && model.packageInfo === current && featureWindow(label) == null
        }
        scenario.onActivity {
          assertNull("Obsolete feature dialog: $label", featureWindow(label))
          assertTrue(control.isShowing)
        }
      } finally {
        scenario.onActivity {
          featureWindow(label)?.findViewById<android.view.View>(android.R.id.button1)?.performClick()
          control.dismiss()
        }
      }
    }
  }

  @Test fun reinstalledPackageKeepsAvailableOnlineAction() = withOnlineRule { scenario ->
    scenario.onActivity { assertTrue(it.hasOnlineAction()) }
    scenario.moveToState(Lifecycle.State.CREATED)
    current = fixture(2)
    scenario.moveToState(Lifecycle.State.RESUMED)
    val model = awaitModel(scenario) { it.rendered && it.packageInfo === current }
    scenario.onActivity { host ->
      assertTrue(model.onlineStatisticRulesAvailable.value)
      assertTrue("An unchanged catalog must not lose its toolbar action", host.hasOnlineAction())
    }
  }

  private fun AppDetailActivity.hasOnlineAction(): Boolean {
    val adapter = findViewById<RecyclerView>(R.id.rv_toolbar).adapter as AppDetailToolbarAdapter
    return adapter.data.any { it.action == AppDetailToolbarAction.ONLINE_RULE_ANALYSIS }
  }

  private fun withOnlineRule(block: (ActivityScenario<AppDetailActivity>) -> Unit) {
    // Publish availability after the initial toolbar bind, then keep it true across the reload.
    val selected = CompletableDeferred<List<StatisticDefinition>>()
    val catalog = object : StatisticCatalogRepository by GlobalContext.get().get<StatisticCatalogRepository>() {
      override suspend fun getSelectedStatistics() = selected.await()
    }
    loadKoinModules(module { factory { AnalyzeAppStatisticRulesUseCase(catalog, get()) } })
    try {
      withActivity { scenario ->
        awaitModel(scenario) { it.rendered }
        val title = StatisticTitleSpec(translations = mapOf("en" to "Fixture"))
        val predicate = StatisticPredicateSpec(
          title,
          title,
          evidence = StatisticEvidence.TARGET_SDK,
          operator = StatisticComparisonOperator.GREATER_THAN_OR_EQUAL,
          value = StatisticPredicateValue(integer = 1)
        )
        val rule = StatisticDefinition(
          "official.fixture",
          1,
          StatisticSource.OFFICIAL,
          title,
          StatisticIconSpec(),
          StatisticCalculationSpec(StatisticCalculationKind.PREDICATE, predicate = predicate)
        )
        selected.complete(listOf(rule))
        awaitDetail(scenario) { host, model -> model.onlineStatisticRulesAvailable.value && host.hasOnlineAction() }
        block(scenario)
      }
    } finally {
      loadKoinModules(module { factory { AnalyzeAppStatisticRulesUseCase(get(), get()) } })
    }
  }

  @Test fun lateUninstallCannotReplaceANewerSessionForTheSamePackage() = withActivity { scenario ->
    val model = awaitModel(scenario) { it.rendered }
    val initial = model.analysisId
    val started = CountDownLatch(1)
    val release = CountDownLatch(1)
    val completed = CountDownLatch(1)
    probe = {
      started.countDown()
      assertTrue(release.await(10, TimeUnit.SECONDS))
      throw PackageManager.NameNotFoundException(name)
    }
    try {
      scenario.onActivity { host ->
        host.broadcast(Intent.ACTION_PACKAGE_REMOVED)
        host.installationCheck!!.invokeOnCompletion { completed.countDown() }
      }
      assertTrue(started.await(5, TimeUnit.SECONDS))
      current = fixture(3)
      scenario.onActivity { model.loadAppDetailPackage(name) }
      awaitModel(scenario) { it.rendered && it.packageInfo.firstInstallTime == 3L }
    } finally {
      release.countDown()
    }
    assertTrue(completed.await(5, TimeUnit.SECONDS))
    scenario.onActivity {
      assertTrue(!it.isFinishing)
      assertEquals(initial + 1, model.analysisId)
      assertSame(current, model.packageInfo)
    }
  }

  private fun AppDetailActivity.broadcast(action: String, replacing: Boolean = false) {
    requestPackageReceiver.onReceive(this, Intent(action, Uri.parse("package:$name")).putExtra(Intent.EXTRA_REPLACING, replacing))
  }

  private fun awaitModel(scenario: ActivityScenario<AppDetailActivity>, ready: (DetailViewModel) -> Boolean) = awaitDetail(scenario) { _, model -> ready(model) }

  private fun awaitDetail(
    scenario: ActivityScenario<AppDetailActivity>,
    ready: (AppDetailActivity, DetailViewModel) -> Boolean
  ): DetailViewModel {
    val deadline = SystemClock.elapsedRealtime() + 10000
    while (SystemClock.elapsedRealtime() < deadline) {
      var result: DetailViewModel? = null
      instrumentation.runOnMainSync {
        scenario.onActivity { host ->
          result = ViewModelProvider(host)[DetailViewModel::class.java].takeIf { ready(host, it) }
        }
      }
      result?.let { return it }
      SystemClock.sleep(20)
    }
    error("The expected detail session was not published")
  }

  private fun withActivity(block: (ActivityScenario<AppDetailActivity>) -> Unit) {
    loadKoinModules(module { factory { useCase } })
    try {
      val intent = Intent(context, AppDetailActivity::class.java).putExtra(EXTRA_PACKAGE_NAME, name)
      ActivityScenario.launch<AppDetailActivity>(intent).use(block)
    } finally {
      loadKoinModules(module { factory { GetAppDetailPackageUseCase(get()) } })
    }
  }
}
