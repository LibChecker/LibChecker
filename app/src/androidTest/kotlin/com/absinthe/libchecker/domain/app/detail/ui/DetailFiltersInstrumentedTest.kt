package com.absinthe.libchecker.domain.app.detail.ui

import android.content.Intent
import android.graphics.drawable.TransitionDrawable
import android.os.Bundle
import android.os.SystemClock
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.widget.SearchView
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager2.widget.ViewPager2
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.ACTION
import com.absinthe.libchecker.annotation.ACTION_IN_RULES
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.PERMISSION
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.annotation.SIGNATURES
import com.absinthe.libchecker.annotation.STATIC
import com.absinthe.libchecker.domain.app.detail.content.AppDetailComponentChips
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_PACKAGE_NAME
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.domain.app.detail.ui.adapter.LibStringAdapter
import com.absinthe.libchecker.domain.app.detail.ui.base.BaseDetailFragment
import com.absinthe.libchecker.domain.app.detail.ui.base.EXTRA_TYPE
import com.absinthe.libchecker.domain.app.detail.ui.dialog.EXTRA_LIB_NAME
import com.absinthe.libchecker.domain.app.detail.ui.dialog.EXTRA_LIB_TYPE
import com.absinthe.libchecker.domain.app.detail.ui.dialog.EXTRA_ORIG_PERM_NAME
import com.absinthe.libchecker.domain.app.detail.ui.dialog.EXTRA_SIGNATURE_DETAIL
import com.absinthe.libchecker.domain.app.detail.ui.dialog.LibDetailDialogFragment
import com.absinthe.libchecker.domain.app.detail.ui.dialog.PermissionDetailDialogFragment
import com.absinthe.libchecker.domain.app.detail.ui.dialog.SignatureDetailBSDFragment
import com.absinthe.libchecker.domain.app.detail.ui.view.FeatureLabelView
import com.absinthe.libchecker.domain.app.detail.ui.view.ProcessBarView
import com.absinthe.libchecker.domain.statistics.reference.ui.EXTRA_REF_NAME
import com.absinthe.libchecker.domain.statistics.reference.ui.EXTRA_REF_TYPE
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer.is16KBAligned
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DetailFiltersInstrumentedTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private lateinit var activity: AppDetailActivity
  private val target = "com.google.android.gms"
  private fun intent(pkg: String) = Intent(context, AppDetailActivity::class.java).putExtra(EXTRA_PACKAGE_NAME, pkg)
  private val AppDetailActivity.model get() = ViewModelProvider(this)[DetailViewModel::class.java]
  private val AppDetailActivity.search get() = getToolbar().menu.findItem(R.id.search)
  private val AppDetailActivity.bar get() = findViewById<ViewGroup>(R.id.detail_toolbar_container).children.filterIsInstance<ProcessBarView>().firstOrNull()

  private val AppDetailActivity.pages get() = supportFragmentManager.fragments.filterIsInstance<BaseDetailFragment<*>>()
  private val AppDetailActivity.activePage get() = pages.singleOrNull {
    it.isResumed && it.view?.isShown == true && it.arguments?.getInt(EXTRA_TYPE) == model.tabs.state.value.selectedType
  }

  private fun AppDetailActivity.select(type: Int): Boolean {
    val pager = findViewById<ViewPager2>(R.id.viewpager)
    val adapter = pager.adapter ?: return false
    val index = (0 until adapter.itemCount).firstOrNull { adapter.getItemId(it) == type.toLong() } ?: return false
    if (pager.currentItem != index) pager.setCurrentItem(index, false)
    return model.tabs.state.value.selectedType == type && activePage != null
  }

  private fun AppDetailActivity.names() = (activePage!!.getRecyclerView().adapter as LibStringAdapter)
    .data.map { it.item.name }

  private fun onActivity(block: (AppDetailActivity) -> Unit) {
    var result: Result<Unit>? = null
    instrumentation.runOnMainSync { result = runCatching { block(activity) } }
    checkNotNull(result).getOrThrow()
  }

  private fun await(label: String, condition: AppDetailActivity.() -> Boolean) {
    val deadline = SystemClock.uptimeMillis() + 15_000
    while (SystemClock.uptimeMillis() < deadline) {
      var ready = false
      onActivity { ready = it.condition() }
      if (ready) return
      SystemClock.sleep(40)
    }
    onActivity { host ->
      val pages = host.pages.map { "${it.javaClass.simpleName}:${it.lifecycle.currentState}:shown=${it.view?.isShown}:owner=${it.pagerSession}" }
      error(
        "Timed out: $label; state=${host.model.tabs.state.value}, pager=${host.findViewById<ViewPager2>(R.id.viewpager).currentItem}, " +
          "counts=${host.model.filters.itemCounts.value}, pages=$pages"
      )
    }
  }

  @Test
  fun tappingTabsScrollsThroughIntermediateOffsetsInBothDirections() {
    activity = instrumentation.startActivitySync(intent(context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as AppDetailActivity
    try {
      await("native page ready") { select(NATIVE) && findViewById<ViewPager2>(R.id.viewpager).isLaidOut }
      val pager = activity.findViewById<ViewPager2>(R.id.viewpager)
      val tabs = activity.findViewById<TabLayout>(R.id.tab_layout)
      var sawIntermediateOffset = false
      val callback = object : ViewPager2.OnPageChangeCallback() {
        override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
          if (positionOffset > 0f && positionOffset < 1f) sawIntermediateOffset = true
        }
      }
      onActivity { pager.registerOnPageChangeCallback(callback) }
      try {
        for (position in listOf(1, 0)) {
          onActivity {
            sawIntermediateOffset = false
            checkNotNull(tabs.getTabAt(position)).view.performClick()
          }
          await("tab $position settled") {
            pager.currentItem == position && pager.scrollState == ViewPager2.SCROLL_STATE_IDLE && activePage != null
          }
          onActivity { assertTrue("Tab $position switched without scrolling", sawIntermediateOffset) }
        }
      } finally {
        onActivity { pager.unregisterOnPageChangeCallback(callback) }
      }
    } finally {
      onActivity { it.finish() }
    }
  }

  @Test
  fun firstPermissionVisitRejectsRowsPreparedBeforeSearch() {
    assumeTrue(runCatching { context.packageManager.getApplicationInfo(target, 0) }.isSuccess)
    activity = instrumentation.startActivitySync(intent(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as AppDetailActivity
    try {
      await("permissions prepared while native is active") {
        select(NATIVE) && model.tabs.initialPermissionPage()?.rows?.isNotEmpty() == true
      }
      val query = "location"
      lateinit var expected: Set<String>
      onActivity { host ->
        val rows = checkNotNull(host.model.tabs.initialPermissionPage()).rows
        expected = rows.filter {
          it.item.name.contains(query, true) || it.item.source?.contains(query, true) == true
        }.map { it.item.name }.toSet()
        assertTrue(expected.size in 1 until rows.size)
        host.model.filters.search(query)
        assertEquals(null, host.model.tabs.initialPermissionPage())
      }
      await("first permission visit uses the current query") {
        select(PERMISSION) && names().toSet() == expected
      }
    } finally {
      onActivity { it.finish() }
    }
  }

  @Test
  fun sharedComponentLoadKeepsAllFourGroupsSeparate() {
    activity = instrumentation.startActivitySync(intent(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as AppDetailActivity
    try {
      for (type in listOf(RECEIVER, PROVIDER, ACTIVITY, SERVICE)) {
        val expected = PackageUtils.getComponentStringList(target, type, isSimpleName = true).sorted()
        assertTrue(expected.isNotEmpty())
        await("component group $type") { select(type) && names().sorted() == expected }
      }
    } finally {
      onActivity { it.finish() }
    }
  }

  @Test
  fun componentReplacementRebindsVisibleRowsAfterSearchEmptyAndSort() {
    activity = instrumentation.startActivitySync(intent(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as AppDetailActivity
    var previousMode: Int? = null
    fun AppDetailActivity.firstRowMatches(): Boolean {
      val list = activePage!!.getRecyclerView()
      val row = list.findViewHolderForAdapterPosition(0)?.itemView as? ViewGroup ?: return false
      val name = names().firstOrNull()?.substringAfterLast('.') ?: return false
      return !list.isLayoutRequested && row.descendants.filterIsInstance<TextView>().any { name in it.text }
    }
    try {
      await("services") { select(SERVICE) && names().size > 1 && firstRowMatches() }
      lateinit var original: List<String>
      onActivity {
        original = it.names()
        it.model.filters.search("no-such-service-987654321")
      }
      await("empty services") { names().isEmpty() }
      onActivity {
        it.model.filters.search("discarded")
        it.model.filters.search("auth")
      }
      await("latest query visible") {
        names().size in 1 until original.size && names().all { it.contains("auth", true) } && firstRowMatches()
      }
      onActivity { it.model.filters.search("") }
      await("all services restored") { names() == original && firstRowMatches() }
      onActivity {
        previousMode = it.model.filters.state.value.sortMode
        it.model.filters.toggleSortMode()
      }
      await("sorted rows rebound") {
        val sorted = names()
        sorted != original && sorted.sorted() == original.sorted() && firstRowMatches()
      }
    } finally {
      onActivity {
        previousMode?.let(it.model.filters::setSortMode)
        it.finish()
      }
    }
  }

  @Test
  fun mergedPagesOpenTheMatchingDialogForRealRows() {
    assumeTrue(runCatching { context.packageManager.getApplicationInfo(target, 0) }.isSuccess)
    activity = instrumentation.startActivitySync(intent(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as AppDetailActivity
    try {
      for (type in listOf(SERVICE, PERMISSION, SIGNATURES)) {
        await("visible row for type $type") {
          select(type) && names().isNotEmpty() && activePage!!.getRecyclerView().findViewHolderForAdapterPosition(0) != null
        }
        onActivity { host ->
          val page = checkNotNull(host.activePage)
          val list = page.getRecyclerView()
          val row = (list.adapter as LibStringAdapter).data.first()
          assertTrue(checkNotNull(list.findViewHolderForAdapterPosition(0)).itemView.performClick())
          page.childFragmentManager.executePendingTransactions()
          val dialog = page.childFragmentManager.fragments.filterIsInstance<DialogFragment>().single()
          assertTrue(dialog.requireDialog().isShowing)
          val args = dialog.requireArguments()
          when (type) {
            SERVICE -> {
              assertTrue(dialog is LibDetailDialogFragment)
              val expectedType = if (row.rule?.libType == ACTION_IN_RULES) ACTION else SERVICE
              assertEquals(expectedType, args.getInt(EXTRA_LIB_TYPE))
              assertEquals(row.rule?.libName ?: row.item.name, args.getString(EXTRA_LIB_NAME))
              assertTrue(host.model.buildDetailItemLongClickActions(row, target, type).integrationsAvailable)
            }

            PERMISSION -> {
              assertTrue(dialog is PermissionDetailDialogFragment)
              assertEquals(row.item.name, args.getString(EXTRA_ORIG_PERM_NAME))
              val menu = host.model.buildDetailItemLongClickActions(row, target, type)
              assertTrue(menu.providerPermissionAvailable && !menu.integrationsAvailable && menu.reference != null)
            }

            SIGNATURES -> {
              assertTrue(dialog is SignatureDetailBSDFragment)
              assertEquals(row.item.source, args.getString(EXTRA_SIGNATURE_DETAIL))
            }
          }
          dialog.dismissNow()
        }
      }
    } finally {
      onActivity { it.finish() }
    }
  }

  @Test
  fun referenceIntentSelectsAndHighlightsPermissionWithoutReplayingAfterRecreationOrSwitch() {
    assumeTrue(runCatching { context.packageManager.getApplicationInfo(target, 0) }.isSuccess)
    val permission = "android.permission.INTERNET"
    val launch = intent(target).putExtra(EXTRA_REF_TYPE, PERMISSION).putExtra(EXTRA_REF_NAME, permission)
    activity = instrumentation.startActivitySync(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as AppDetailActivity
    try {
      await("reference selects the permission page and highlights the committed row") {
        val nav = model.tabs.state.value.navigation
        val list = activePage?.getRecyclerView() ?: return@await false
        if (nav.selectedType != PERMISSION || nav.pending != null || nav.highlights[PERMISSION] != permission) return@await false
        val index = names().indexOf(permission)
        index >= 0 && list.findViewHolderForAdapterPosition(index)?.itemView?.background is TransitionDrawable
      }
      await("ELF discovery runs without opening the native list") { model.contentState.nativeLibTabs.value?.isNotEmpty() == true }
      onActivity { assertEquals(null, it.model.contentState.nativeLibItems.value) }
      await("user selects another tab") { select(SERVICE) && names().size > 80 }
      fun AppDetailActivity.anchor(): Pair<String, Int>? {
        val list = activePage?.getRecyclerView() ?: return null
        val layout = list.layoutManager ?: return null
        val child = layout.getChildAt(0) ?: return null
        val name = names().getOrNull(list.getChildAdapterPosition(child)) ?: return null
        return name to (layout.getDecoratedTop(child) - list.paddingTop)
      }
      onActivity { it.activePage!!.getRecyclerView().scrollToPosition(80) }
      var before: Pair<String, Int>? = null
      await("service list moves away from the first row") {
        before = anchor()
        before != null && before?.first != names().firstOrNull()
      }
      val monitor = instrumentation.addMonitor(AppDetailActivity::class.java.name, null, false)
      try {
        onActivity { it.recreate() }
        activity = instrumentation.waitForMonitorWithTimeout(monitor, 15_000) as AppDetailActivity
      } finally {
        instrumentation.removeMonitor(monitor)
      }
      await("restore selection without replaying the intent") {
        val nav = model.tabs.state.value.navigation
        nav.selectedType == SERVICE && nav.pending == null && nav.highlights[PERMISSION] == permission &&
          activePage != null && model.filters.itemCounts.value[SERVICE]?.let { it > 0 } == true
      }
      await("restore the same service row and offset after the list commits") { anchor() == before }
      onActivity { it.startActivity(intent(context.packageName)) }
      await("new source drops old highlights") {
        model.loadedPackageSource == context.packageName && model.tabs.state.value.navigation.let {
          it.selectedType == NATIVE && it.pending == null && it.highlights.isEmpty()
        }
      }
    } finally {
      onActivity { it.finish() }
    }
  }

  @Test
  fun alignedPackageShowsHeaderBadgeBeforeNativePageAndAfterRecreation() {
    val candidates = listOf(target, "com.android.chrome", "com.google.android.apps.maps", "com.google.android.apps.photos", context.packageName)
    val aligned = candidates.firstOrNull { name ->
      val info = runCatching {
        context.packageManager.getPackageInfo(name, 0)
      }.getOrElse { failure ->
        if (failure !is android.content.pm.PackageManager.NameNotFoundException) throw failure
        return@firstOrNull false
      }
      info.is16KBAligned().also { result ->
        instrumentation.sendStatus(0, Bundle().apply { putString("alignment", "$name=$result") })
      }
    }
    assumeTrue("Requires an installed 16 KB aligned package", aligned != null)
    val launch = intent(checkNotNull(aligned)).putExtra(EXTRA_REF_TYPE, PERMISSION).putExtra(EXTRA_REF_NAME, "android.permission.INTERNET")
    activity = instrumentation.startActivitySync(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as AppDetailActivity
    fun AppDetailActivity.showsBadge() = model.tabs.state.value.selectedType == PERMISSION &&
      findViewById<ViewGroup>(R.id.header_content_layout).descendants.filterIsInstance<FeatureLabelView>()
        .any { it.contentDescription == getString(R.string.lib_detail_dialog_title_16kb_page_size) }
    try {
      await("alignment badge on direct permission entry") { showsBadge() }
      val monitor = instrumentation.addMonitor(AppDetailActivity::class.java.name, null, false)
      try {
        onActivity { it.recreate() }
        activity = instrumentation.waitForMonitorWithTimeout(monitor, 15_000) as AppDetailActivity
      } finally {
        instrumentation.removeMonitor(monitor)
      }
      await("alignment badge after restoring Permissions") { showsBadge() }
      onActivity { assertEquals(null, it.model.contentState.nativeLibItems.value) }
    } finally {
      onActivity { it.finish() }
    }
  }

  @Test
  fun processBarTracksProcessChangesEvenWhenTheRowCountStaysZero() {
    activity = instrumentation.startActivitySync(intent(context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as AppDetailActivity
    var changedMode = false
    fun publish(processes: Set<String>) = onActivity { host ->
      val empty = AppDetailComponentChips(emptyList(), emptyList(), emptyList(), emptyList(), processes)
      runBlocking { host.model.contentState.emitComponents(empty) { 1 } }
    }
    try {
      await("component load completes") { select(SERVICE) && model.contentState.componentsMap[SERVICE].value != null }
      onActivity {
        changedMode = !it.model.filters.state.value.processMode
        if (changedMode) it.model.filters.setProcessMode(true)
      }
      publish(emptySet())
      await("empty page without processes") { bar == null && model.filters.itemCounts.value[SERVICE] == 0 }
      publish(setOf("main", ":remote"))
      await("processes appear independently of the row count") {
        bar?.adapter?.itemCount == 2 && model.filters.itemCounts.value[SERVICE] == 0
      }
      publish(emptySet())
      await("obsolete controls disappear") { bar == null }
    } finally {
      onActivity {
        if (changedMode) it.model.filters.setProcessMode(false)
        it.finish()
      }
    }
  }

  @Test
  fun nativeSelectionSurvivesRecreationAndInactivePagesStayLazy() {
    assumeTrue(runCatching { context.packageManager.getApplicationInfo(target, 0) }.isSuccess)
    activity = instrumentation.startActivitySync(intent(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as AppDetailActivity
    try {
      await("native and static discovery") {
        select(NATIVE) && model.tabs.state.value.hasStatic != null && names().isNotEmpty()
      }
      fun AppDetailActivity.abiTabs() = activePage!!.requireView().findViewById<TabLayout>(R.id.tab_layout)
      lateinit var selected: String
      onActivity { host ->
        val tabs = host.model.tabs
        val state = tabs.state.value
        assertEquals(state.hasStatic, STATIC in state.types)
        assertEquals(null, host.model.contentState.componentsMap[SERVICE].value)
        assumeTrue("Requires a multi-ABI installation", state.abis.size > 1)
        selected = state.abis.first { it != state.selectedAbi }
        val layout = host.abiTabs()
        val original = checkNotNull(layout.getTabAt(layout.selectedTabPosition))
        val alternate = checkNotNull(layout.getTabAt(state.abis.indexOf(selected)))
        alternate.select()
        original.select()
        alternate.select()
      }
      fun AppDetailActivity.matchesAbi(): Boolean {
        val expected = model.contentState.nativeLibItemsFor(selected) ?: return false
        return select(NATIVE) && model.tabs.state.value.selectedAbi == selected &&
          abiTabs().getTabAt(abiTabs().selectedTabPosition)?.text == selected &&
          names().sorted() == expected.map { it.name }.sorted() && names().isNotEmpty()
      }
      await("latest ABI wins") { matchesAbi() }
      lateinit var loadedRows: List<*>
      onActivity { loadedRows = checkNotNull(it.model.contentState.nativeLibItems.value) }
      val monitor = instrumentation.addMonitor(AppDetailActivity::class.java.name, null, false)
      try {
        onActivity { it.recreate() }
        activity = instrumentation.waitForMonitorWithTimeout(monitor, 15_000) as AppDetailActivity
      } finally {
        instrumentation.removeMonitor(monitor)
      }
      await("restored ABI rows") { matchesAbi() }
      onActivity { assertSame(loadedRows, it.model.contentState.nativeLibItems.value) }
    } finally {
      onActivity { it.finish() }
    }
  }

  @Test
  fun searchProcessAndPermissionsSurviveRecreationButNotPackageSwitch() {
    assumeTrue(
      "Requires Google Play services",
      runCatching {
        context.packageManager.getApplicationInfo(target, 0)
      }.isSuccess
    )
    activity = instrumentation.startActivitySync(intent(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as AppDetailActivity
    var changedMode = false
    try {
      await("service rows") { select(SERVICE) && names().isNotEmpty() }
      lateinit var process: String
      lateinit var searchTerm: String
      lateinit var expected: Set<String>
      var index = -1
      onActivity { host ->
        val filters = host.model.filters
        if (!filters.state.value.processMode) {
          filters.setProcessMode(true)
          changedMode = true
        }
        val rows = checkNotNull(host.model.contentState.componentsMap[SERVICE].value)
        val group = rows.filter { it.item.process != null }.groupBy { it.item.process!! }.maxBy { it.value.size }
        process = group.key
        index = host.model.contentState.processesMap.value.keys.indexOf(process)
        searchTerm = group.value.first().item.name
        expected = group.value.filter { it.item.name.contains(searchTerm, true) }.map { it.item.name }.toSet()
        check(index >= 0)
      }
      await("process chip") {
        bar?.scrollToPosition(index)
        bar?.findViewHolderForAdapterPosition(index) != null
      }
      onActivity { host ->
        assertTrue(host.bar!!.findViewHolderForAdapterPosition(index)!!.itemView.performClick())
        host.search.expandActionView()
        (host.search.actionView as SearchView).apply {
          setQuery("missing-result", false)
          setQuery(searchTerm, false)
          clearFocus()
        }
      }
      await("combined service filter") {
        model.filters.state.value.process == process && names().toSet() == expected && model.filters.itemCounts.value[SERVICE] == expected.size
      }
      onActivity { (it.search.actionView as SearchView).setQuery("", false) }
      await("clearing search retains process") {
        names().toSet() == model.contentState.componentsMap[SERVICE].value!!.filter { it.item.process == process }.map { it.item.name }.toSet()
      }
      await("permission chip") { select(PERMISSION) && bar?.findViewHolderForAdapterPosition(0) != null }
      onActivity { host ->
        assertTrue(host.bar!!.findViewHolderForAdapterPosition(0)!!.itemView.performClick())
        (host.search.actionView as SearchView).apply {
          setQuery("permission", false)
          clearFocus()
        }
      }
      await("ungranted permissions only") {
        val rows = model.contentState.permissionsItems.value.orEmpty()
        val expectedPermissions = rows.filter {
          it.item.size == 0L && (it.item.name.contains("permission", true) || it.item.source?.contains("permission", true) == true)
        }
        expectedPermissions.isNotEmpty() && names().toSet() == expectedPermissions.map { it.item.name }.toSet()
      }
      val monitor = instrumentation.addMonitor(AppDetailActivity::class.java.name, null, false)
      try {
        onActivity { it.recreate() }
        activity = instrumentation.waitForMonitorWithTimeout(monitor, 15_000) as AppDetailActivity
      } finally {
        instrumentation.removeMonitor(monitor)
      }
      await("restored permission page and search widget") {
        val state = model.filters.state.value
        model.tabs.state.value.selectedType == PERMISSION && state.onlyNotGranted && state.process == process &&
          search.isActionViewExpanded && (search.actionView as SearchView).query.toString() == "permission" &&
          model.filters.itemCounts.value[PERMISSION]?.let { it > 0 } == true
      }
      onActivity { it.startActivity(intent(context.packageName)) }
      await("new package clears temporary filters") {
        model.loadedPackageSource == context.packageName && model.filters.state.value.run {
          query.isEmpty() && this.process == null && !onlyNotGranted
        } && !search.isActionViewExpanded
      }
      onActivity { assertEquals(context.packageName, it.model.packageName()) }
    } finally {
      onActivity {
        if (changedMode && it.model.filters.state.value.processMode) it.model.filters.setProcessMode(false)
        it.finish()
      }
    }
  }
}
