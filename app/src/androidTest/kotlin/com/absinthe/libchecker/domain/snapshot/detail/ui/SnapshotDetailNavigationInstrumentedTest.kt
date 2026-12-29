package com.absinthe.libchecker.domain.snapshot.detail.ui

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Parcel
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.descendants
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.api.bean.LibDetailBean
import com.absinthe.libchecker.appfunctions.EvidenceRecord
import com.absinthe.libchecker.data.snapshot.FileSnapshotDetailPayloadRepository
import com.absinthe.libchecker.database.RulesRepository
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.domain.app.detail.presentation.LibraryInsightViewModel
import com.absinthe.libchecker.domain.app.detail.ui.dialog.LibDetailDialogFragment
import com.absinthe.libchecker.domain.app.repository.AppListSettingsRepository
import com.absinthe.libchecker.domain.app.repository.LibraryDetailRepository
import com.absinthe.libchecker.domain.home.ui.MainActivity
import com.absinthe.libchecker.domain.rules.AndroidRuleIcon
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.domain.rules.RuleInfo
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import com.absinthe.libchecker.domain.snapshot.detail.model.SnapshotDetailDiffTextStyle
import com.absinthe.libchecker.domain.snapshot.detail.presentation.SnapshotDetailViewModel
import com.absinthe.libchecker.domain.snapshot.detail.repository.SnapshotDetailPayloadRepository
import com.absinthe.libchecker.domain.snapshot.detail.usecase.SnapshotDetailSectionBuilder
import com.absinthe.libchecker.domain.snapshot.list.ui.SnapshotNoDiffBSDFragment
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.domain.snapshot.track.ui.TrackActivity
import com.absinthe.libchecker.ui.navigation.showLibraryDetail
import com.google.android.material.tabs.TabLayout
import java.io.File
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class SnapshotDetailNavigationInstrumentedTest {
  @Test fun libraryDetailsRestoreLanguageWithoutCreatingAppOrInsightSessions() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val koin = GlobalContext.get()
    val payloads = koin.get<SnapshotDetailPayloadRepository>()
    val details = koin.get<LibraryDetailRepository>()
    val settings = koin.get<RuleSettingsRepository>()
    val languages = object : RuleSettingsRepository by settings {
      override var preferredRuleLanguage = "en"
    }

    // A provider consults its factory only for a missing model. Never create a real model to inspect the store.
    class MissingModel : RuntimeException()
    val missing = viewModelFactory {
      initializer<DetailViewModel> { throw MissingModel() }
      initializer<LibraryInsightViewModel> { throw MissingModel() }
    }
    suspend fun <T : FragmentActivity> verify(scenario: ActivityScenario<T>) {
      languages.preferredRuleLanguage = "en"
      scenario.onActivity { host ->
        repeat(2) { host.supportFragmentManager.showLibraryDetail("libsample.so", NATIVE, "fixture") }
      }
      for (index in 0..1) {
        if (index == 1) scenario.recreate()
        withTimeout(10_000) {
          var ready = false
          while (!ready) {
            scenario.onActivity { host ->
              val dialog = host.supportFragmentManager.fragments.filterIsInstance<LibDetailDialogFragment>().single()
              val views = (dialog.requireView() as ViewGroup).descendants
              val label = if (index == 0) "Fixture English" else "Fixture French"
              if (views.filterIsInstance<TextView>().none { it.isShown && it.text.toString() == label }) return@onActivity
              assertThrows(MissingModel::class.java) { ViewModelProvider(host, missing)[DetailViewModel::class.java] }
              assertThrows(MissingModel::class.java) { ViewModelProvider(dialog, missing)[LibraryInsightViewModel::class.java] }
              val tabs = views.filterIsInstance<TabLayout>().single()
              assertEquals(index, tabs.selectedTabPosition)
              if (index == 0) checkNotNull(tabs.getTabAt(1)).select()
              assertEquals("fr", languages.preferredRuleLanguage)
              ready = true
            }
            if (!ready) delay(20)
          }
        }
      }
    }
    try {
      koin.declare<SnapshotDetailPayloadRepository>(object : SnapshotDetailPayloadRepository by payloads {
        override suspend fun load(id: String) = snapshotDiffItem().copy(packageName = context.packageName)
      })
      koin.declare<RuleSettingsRepository>(languages)
      koin.declare<LibraryDetailRepository>(object : LibraryDetailRepository by details {
        override suspend fun requestLibraryDetail(categoryDir: String, libPath: String): LibDetailBean {
          assertEquals("native-libs/regex", categoryDir)
          assertEquals("fixture", libPath)
          fun entry(code: String, label: String) = LibDetailBean.Data(code, LibDetailBean.DataBean(label, "Team", emptyList(), "Description", ""))
          return LibDetailBean(listOf(entry("en", "Fixture English"), entry("fr", "Fixture French")), "fixture")
        }
      })
      ActivityScenario.launch(MainActivity::class.java).use { verify(it) }
      ActivityScenario.launch<SnapshotDetailActivity>(snapshotDetailIntent(context, "fixture")).use { verify(it) }
    } finally {
      koin.declare(details)
      koin.declare(settings)
      koin.declare(payloads)
    }
  }

  @Test fun newInstallPopupShowsBothInstallationAndIncompleteActivities() = runBlocking {
    val koin = GlobalContext.get()
    val original = koin.get<SnapshotDetailPayloadRepository>()
    val item = snapshotDiffItem().copy(
      newInstalled = true,
      activitiesDiff = SnapshotDiffItem.DiffNode("[]"),
      activitiesIncomplete = true,
      changed = 0
    )
    try {
      koin.declare<SnapshotDetailPayloadRepository>(object : SnapshotDetailPayloadRepository by original {
        override suspend fun load(id: String) = item
      })
      ActivityScenario.launch(TrackActivity::class.java).use { scenario ->
        val popup = SnapshotNoDiffBSDFragment.newInstance("partial-new")
        scenario.onActivity { popup.showNow(it.supportFragmentManager, "partial-new") }
        withTimeout(10_000) {
          var ready = false
          while (!ready) {
            scenario.onActivity { activity ->
              val labels = (popup.requireView() as ViewGroup).descendants.filterIsInstance<TextView>()
                .filter { it.isShown && it.getGlobalVisibleRect(Rect()) }.map { it.text.toString() }.toList()
              ready = labels.any { activity.getString(R.string.snapshot_detail_new_install_title) in it }
              if (ready) assertTrue("New install hides incomplete activities", labels.any { activity.getString(R.string.snapshot_activities_incomplete) in it })
            }
            if (!ready) delay(20)
          }
        }
      }
    } finally {
      koin.declare(original)
    }
  }

  @Test fun incompleteActivitiesReplaceTheEmptyMessageAndLeaveKnownServiceChangesVisible() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val koin = GlobalContext.get()
    val original = koin.get<SnapshotDetailPayloadRepository>()
    val partial = snapshotDiffItem().copy(
      packageName = context.packageName,
      activitiesDiff = SnapshotDiffItem.DiffNode("""["old.Activity"]"""),
      activitiesIncomplete = true,
      changed = 0
    )
    val mixed = partial.copy(servicesDiff = SnapshotDiffItem.DiffNode("[]", """["sdk.KnownService"]"""), added = 1)
    val unavailable = mixed.copy(
      activitiesIncomplete = false,
      otherDetailsIncomplete = true,
      permissionsDiff = SnapshotDiffItem.DiffNode("", """["unknown.permission"]""")
    )
    val complete = snapshotDiffItem().copy(packageName = context.packageName, changed = 0)
    val missing = complete.copy(
      otherDetailsIncomplete = true,
      servicesDiff = SnapshotDiffItem.DiffNode("", """["unknown.Service"]""")
    )
    val cases = mapOf("partial" to partial, "mixed" to mixed, "unavailable" to unavailable, "missing" to missing, "complete" to complete)
    val noVisibleChanges = context.getString(R.string.snapshot_no_visible_changes)
    val unchanged = context.getString(R.string.snapshot_empty_list_title)
    try {
      koin.declare<SnapshotDetailPayloadRepository>(object : SnapshotDetailPayloadRepository by original {
        override suspend fun load(id: String) = cases.getValue(id)
      })
      for (id in cases.keys) {
        val warning = context.getString(R.string.snapshot_activities_incomplete)
        ActivityScenario.launch<SnapshotDetailActivity>(snapshotDetailIntent(context, id)).use { scenario ->
          withTimeout(10_000) {
            var ready = false
            while (!ready) {
              scenario.onActivity { host ->
                val labels = host.binding.root.descendants.filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()
                val hasService = labels.any { "KnownService" in it }
                val rendered = when (id) {
                  "missing", "complete" -> unchanged in labels || noVisibleChanges in labels
                  "partial" -> warning in labels
                  else -> hasService
                }
                if (rendered) {
                  assertEquals(id == "partial" || id == "mixed", warning in labels)
                  assertEquals(id == "complete", unchanged in labels)
                  assertEquals(id == "missing", noVisibleChanges in labels)
                  assertFalse(labels.any { "unknown.Service" in it })
                  assertFalse(labels.any { "old.Activity" in it })
                  assertFalse(labels.any { "unknown.permission" in it })
                  ready = true
                }
              }
              if (!ready) delay(20)
            }
          }
        }
      }
    } finally {
      koin.declare(original)
    }
  }

  @Test fun boundedReportMatchesDisplayedDetailsWithoutRenderingOffPageRows() = runBlocking {
    val koin = GlobalContext.get()
    var lookups = 0
    val catalog = object : RuleCatalog by RulesRepository {
      override suspend fun getRule(name: String, type: Int, regex: Boolean): RuleInfo? {
        lookups++
        return if (type == ACTIVITY) RuleInfo(name, type, "Known SDK", AndroidRuleIcon(42, false)) else null
      }
    }
    val plain = object : AppListSettingsRepository by koin.get<AppListSettingsRepository>() {
      override val colorfulRuleIcon: Boolean get() = error("A text report must not load icon preferences")
    }
    val context = ApplicationProvider.getApplicationContext<Context>()
    val display = SnapshotDetailSectionBuilder(context, koin.get(), koin.get(), catalog)
    val reports = SnapshotDetailSectionBuilder(context, koin.get(), plain, catalog)
    val sample = snapshotDiffItem().copy(
      servicesDiff = SnapshotDiffItem.DiffNode("[]", """["sdk.Entry"]"""),
      activitiesDiff = SnapshotDiffItem.DiffNode("""["old.Entry"]""", """["sdk.Entry"]"""),
      dexInfoDiff = SnapshotDiffItem.DiffNode(
        "[]",
        """[{"name":"classes10.dex","size":12,"classCount":1,"crc32":1},{"name":"classes2.dex","size":10,"classCount":2,"crc32":2}]"""
      ),
      resourcesSizeDiff = SnapshotDiffItem.DiffNode(10L, 20L)
    )
    val many = (1..120).joinToString(prefix = "[", postfix = "]") { "\"permission.$it\"" }
    val large = sample.copy(permissionsDiff = SnapshotDiffItem.DiffNode("[]", many))
    for (item in listOf(snapshotDiffItem(), sample, large)) {
      val expected = display(item, SnapshotDetailDiffTextStyle(null, arrowColor = 0)).flatMap { section ->
        section.items.map { EvidenceRecord(section.title, it.item.name, it.reportText, it.ruleChip?.label.orEmpty()) }
      }
      if (item === sample) {
        assertEquals(listOf("sdk.Entry", "sdk.Entry", "classes2.dex", "classes10.dex", "resources.arsc"), expected.map { it.name })
        assertEquals(listOf("", "Known SDK"), expected.take(2).map { it.ruleLabel })
      }
      if (item === large) assertTrue(expected.size > 100)
      lookups = 0
      val report = reports.report(item, limit = 100, row = ::EvidenceRecord)
      assertEquals(expected.take(100), report.rows)
      assertEquals(expected.size, report.total)
      assertEquals(report.rows.size, lookups)
    }
  }

  @Test fun catalogChangesReuseParsedDifferencesAndRefreshAccessibilityLabels() = runBlocking {
    val koin = GlobalContext.get()
    val version = MutableStateFlow<Int?>(1)
    val settings = object : RuleSettingsRepository by koin.get<RuleSettingsRepository>() {
      override val activeRuleVersion = version
      override val ruleLanguage = MutableStateFlow("en")
    }
    val catalog = object : RuleCatalog by RulesRepository {
      override suspend fun getRule(name: String, type: Int, regex: Boolean): RuleInfo? {
        check(type == ACTIVITY && name == "sdk.Activity")
        return if (version.value == 2) RuleInfo(name, type, "New SDK", AndroidRuleIcon(42, false)) else null
      }
    }
    val builder = SnapshotDetailSectionBuilder(ApplicationProvider.getApplicationContext(), koin.get(), koin.get(), catalog)
    val model = SnapshotDetailViewModel(koin.get(), builder, koin.get(), koin.get(), koin.get(), settings)
    try {
      val item = snapshotDiffItem().copy(activitiesDiff = SnapshotDiffItem.DiffNode("[]", """["sdk.Activity"]"""))
      model.show(item, SnapshotDetailDiffTextStyle(null, arrowColor = 0))
      suspend fun row(label: String?) = withTimeout(5000) {
        model.sections.filterNotNull().first { it.single().items.single().ruleChip?.label == label }.single().items.single()
      }
      val original = row(null)
      version.value = 2
      val matched = row("New SDK")
      assertSame(original.item, matched.item)
      assertTrue(matched.description.contains("New SDK"))
      version.value = 3
      val removed = row(null)
      assertSame(original.item, removed.item)
      assertEquals(original.description, removed.description)
    } finally {
      model.viewModelScope.cancel()
    }
  }

  @Test fun largePopupArgumentsAndSavedStateStaySmallAndRecreate() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val directory = File(context.cacheDir, "snapshot_details")
    val item = snapshotDiffItem().copy(
      activitiesDiff = SnapshotDiffItem.DiffNode("old".repeat(400000), "new".repeat(400000)),
      newInstalled = true
    )
    val id = FileSnapshotDetailPayloadRepository(directory).save(item)
    try {
      val arguments = SnapshotNoDiffBSDFragment.newInstance(id).requireArguments()
      val parcel = Parcel.obtain()
      val restoredArguments = try {
        parcel.writeBundle(arguments)
        assertTrue("Popup arguments must stay below 4 KiB", parcel.dataSize() < 4096)
        parcel.setDataPosition(0)
        parcel.readBundle(SnapshotNoDiffBSDFragment::class.java.classLoader)!!
      } finally {
        parcel.recycle()
      }
      assertEquals(setOf(EXTRA_PAYLOAD_ID), restoredArguments.keySet())
      assertEquals(item, FileSnapshotDetailPayloadRepository(directory).load(restoredArguments.getString(EXTRA_PAYLOAD_ID)!!))
      val legacyParcel = Parcel.obtain()
      try {
        legacyParcel.writeSerializable(item.legacyActivities())
        assertTrue("Fixture must exceed Binder-sized payloads", legacyParcel.dataSize() > 1000000)
      } finally {
        legacyParcel.recycle()
      }
      ActivityScenario.launch(TrackActivity::class.java).use { scenario ->
        scenario.onActivity {
          SnapshotNoDiffBSDFragment().apply { this.arguments = restoredArguments }
            .showNow(it.supportFragmentManager, "large-popup")
        }
        awaitPopup(scenario)
        scenario.onActivity {
          val fragment = it.supportFragmentManager.findFragmentByTag("large-popup")!!
          val savedState = it.supportFragmentManager.saveFragmentInstanceState(fragment)!!
          val stateParcel = Parcel.obtain()
          try {
            savedState.writeToParcel(stateParcel, 0)
            assertTrue("Popup saved state must stay below 32 KiB", stateParcel.dataSize() < 32768)
          } finally {
            stateParcel.recycle()
          }
        }
        scenario.recreate()
        awaitPopup(scenario)
      }
    } finally {
      File(directory, id).delete()
    }
  }

  @Test fun missingPopupPayloadDismissesAfterRecreation() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val directory = File(context.cacheDir, "snapshot_details")
    val id = FileSnapshotDetailPayloadRepository(directory).save(snapshotDiffItem().copy(newInstalled = true))
    try {
      ActivityScenario.launch(TrackActivity::class.java).use { scenario ->
        scenario.onActivity {
          SnapshotNoDiffBSDFragment.newInstance(id).showNow(it.supportFragmentManager, "large-popup")
        }
        awaitPopup(scenario)
        assertTrue(File(directory, id).delete())
        scenario.recreate()
        repeat(100) {
          var dismissed = false
          scenario.onActivity { dismissed = it.supportFragmentManager.findFragmentByTag("large-popup") == null }
          if (dismissed) return@use
          Thread.sleep(100)
        }
        throw AssertionError("Popup with missing payload was not dismissed")
      }
    } finally {
      File(directory, id).delete()
    }
  }

  private fun awaitPopup(scenario: ActivityScenario<TrackActivity>) {
    repeat(100) {
      var rendered = false
      scenario.onActivity { activity ->
        val popup = activity.supportFragmentManager.findFragmentByTag("large-popup") as? SnapshotNoDiffBSDFragment
        val texts = popup?.view?.let { it as android.view.ViewGroup }?.descendants
          ?.filterIsInstance<TextView>()?.filter { it.isShown }?.map { it.text.toString() }?.toList().orEmpty()
        rendered = "Example" in texts && activity.getString(R.string.snapshot_detail_new_install_title) in texts
      }
      if (rendered) return
      Thread.sleep(100)
    }
    throw AssertionError("Snapshot popup did not render its payload")
  }

  @Test fun switchingAwayCancelsPendingNavigationAndReturningDoesNotReplayIt() = runBlocking {
    withContext(Dispatchers.Main) {
      val owner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry(this)
      }
      owner.lifecycle.currentState = Lifecycle.State.RESUMED
      val saving = CompletableDeferred<Unit>()
      val saved = CompletableDeferred<Unit>()
      var launches = 0
      val pending = launch {
        whileSnapshotNavigationResumed(owner.lifecycle) {
          saving.complete(Unit)
          saved.await()
          launches++
        }
      }
      saving.await()
      owner.lifecycle.currentState = Lifecycle.State.STARTED
      owner.lifecycle.currentState = Lifecycle.State.RESUMED
      saved.complete(Unit)
      pending.join()
      assertTrue(pending.isCancelled)
      assertEquals(0, launches)
      whileSnapshotNavigationResumed(owner.lifecycle) { launches++ }
      assertEquals(1, launches)
      owner.lifecycle.currentState = Lifecycle.State.DESTROYED
    }
  }

  @Test fun inactivePageDoesNotStartSavingOrNavigating() = runBlocking {
    withContext(Dispatchers.Main) {
      val owner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry(this)
      }
      owner.lifecycle.currentState = Lifecycle.State.STARTED
      var started = false
      whileSnapshotNavigationResumed(owner.lifecycle) { started = true }
      assertFalse(started)
      owner.lifecycle.currentState = Lifecycle.State.DESTROYED
    }
  }

  @Test fun largeComparisonActivityCanBeRecreated() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val directory = File(context.cacheDir, "snapshot_details")
    val components = (1..30000).joinToString(prefix = "[", postfix = "]") { "\"com.example.Activity$it\"" }
    val item = snapshotDiffItem().copy(
      servicesDiff = SnapshotDiffItem.DiffNode("[]", """["com.example.RestoredService"]"""),
      activitiesDiff = SnapshotDiffItem.DiffNode(components, components)
    )
    val id = FileSnapshotDetailPayloadRepository(directory).save(item)
    try {
      ActivityScenario.launch<SnapshotDetailActivity>(snapshotDetailIntent(context, id)).use { scenario ->
        awaitPayload(scenario)
        scenario.recreate()
        awaitPayload(scenario)
      }
    } finally {
      File(directory, id).delete()
    }
  }

  private fun awaitPayload(scenario: ActivityScenario<SnapshotDetailActivity>) {
    repeat(100) {
      var rendered = false
      scenario.onActivity { activity ->
        rendered = activity.requirePackageName() == "com.example" &&
          activity.binding.list.descendants.filterIsInstance<TextView>().any { it.isShown && "RestoredService" in it.text }
      }
      if (rendered) return
      Thread.sleep(100)
    }
    throw AssertionError("Snapshot detail did not render the restored service change")
  }

  @Test fun multiMegabyteComparisonUsesSmallParcelAndRestoresWithoutMemoryCache() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val directory = File(context.cacheDir, "navigation-test-${Uuid.random()}")
    try {
      val item = snapshotDiffItem().copy(
        activitiesDiff = SnapshotDiffItem.DiffNode("old".repeat(400000), "new".repeat(400000))
      )
      val id = FileSnapshotDetailPayloadRepository(directory).save(item)
      val intent = snapshotDetailIntent(context, id)
      val parcel = Parcel.obtain()
      try {
        intent.writeToParcel(parcel, 0)
        assertTrue("Intent must stay below 4 KiB", parcel.dataSize() < 4096)
        parcel.setDataPosition(0)
        val restored = Intent.CREATOR.createFromParcel(parcel)
        assertEquals(setOf(EXTRA_PAYLOAD_ID), restored.extras!!.keySet())
        assertEquals(item, FileSnapshotDetailPayloadRepository(directory).load(restored.getStringExtra(EXTRA_PAYLOAD_ID)!!))
      } finally {
        parcel.recycle()
      }
      val legacyParcel = Parcel.obtain()
      try {
        Intent().putExtra("EXTRA_ENTITY", item.legacyActivities()).writeToParcel(legacyParcel, 0)
        assertTrue("Fixture must exceed Binder-sized payloads", legacyParcel.dataSize() > 1000000)
      } finally {
        legacyParcel.recycle()
      }
    } finally {
      directory.deleteRecursively()
    }
  }

  // The activity strings alone exceeded Binder's limit under Java serialization.
  private data class LegacyActivities(val old: String, val new: String?) : java.io.Serializable

  private fun SnapshotDiffItem.legacyActivities() = LegacyActivities(activitiesDiff.old, activitiesDiff.new)

  private fun snapshotDiffItem(dexInfo: String = "[]"): SnapshotDiffItem {
    return SnapshotDiffItem(
      packageName = "com.example",
      updateTime = 1,
      labelDiff = SnapshotDiffItem.DiffNode("Example", "Example"),
      versionNameDiff = SnapshotDiffItem.DiffNode("1", "1"),
      versionCodeDiff = SnapshotDiffItem.DiffNode(1, 1),
      abiDiff = SnapshotDiffItem.DiffNode(0, 0),
      targetApiDiff = SnapshotDiffItem.DiffNode(35, 35),
      compileSdkDiff = SnapshotDiffItem.DiffNode(35, 35),
      minSdkDiff = SnapshotDiffItem.DiffNode(24, 24),
      nativeLibsDiff = SnapshotDiffItem.DiffNode("[]", "[]"),
      servicesDiff = SnapshotDiffItem.DiffNode("[]", "[]"),
      activitiesDiff = SnapshotDiffItem.DiffNode("[]", "[]"),
      receiversDiff = SnapshotDiffItem.DiffNode("[]", "[]"),
      providersDiff = SnapshotDiffItem.DiffNode("[]", "[]"),
      permissionsDiff = SnapshotDiffItem.DiffNode("[]", "[]"),
      metadataDiff = SnapshotDiffItem.DiffNode("[]", "[]"),
      packageSizeDiff = SnapshotDiffItem.DiffNode(1, 1),
      dexInfoDiff = SnapshotDiffItem.DiffNode(dexInfo, dexInfo),
      resourcesSizeDiff = SnapshotDiffItem.DiffNode(1, 1),
      changed = 1
    )
  }
}
