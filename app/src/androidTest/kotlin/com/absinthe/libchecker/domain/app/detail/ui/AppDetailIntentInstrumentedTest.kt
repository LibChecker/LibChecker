package com.absinthe.libchecker.domain.app.detail.ui

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.widget.SearchView
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.toBitmap
import androidx.core.view.ViewCompat
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.platform.view.inspector.WindowInspectorCompat
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.viewpager2.widget.ViewPager2
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.PERMISSION
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.annotation.SIGNATURES
import com.absinthe.libchecker.awaitActivity
import com.absinthe.libchecker.awaitUiState
import com.absinthe.libchecker.constant.options.AdvancedOptions
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.detail.action.IconSource
import com.absinthe.libchecker.domain.app.detail.model.AppDetailToolbarAction
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_PACKAGE_NAME
import com.absinthe.libchecker.domain.app.detail.presentation.DetailContentState
import com.absinthe.libchecker.domain.app.detail.presentation.DetailFeatureState
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.domain.app.detail.presentation.MODE_SORT_BY_LIB
import com.absinthe.libchecker.domain.app.detail.presentation.MODE_SORT_BY_SIZE
import com.absinthe.libchecker.domain.app.detail.ui.adapter.AppDetailToolbarAdapter
import com.absinthe.libchecker.domain.app.detail.ui.adapter.AppPropsAdapter
import com.absinthe.libchecker.domain.app.detail.ui.adapter.FeatureAdapter
import com.absinthe.libchecker.domain.app.detail.ui.adapter.LibStringAdapter
import com.absinthe.libchecker.domain.app.detail.ui.base.BaseDetailFragment
import com.absinthe.libchecker.domain.app.detail.ui.base.EXTRA_TYPE
import com.absinthe.libchecker.domain.app.detail.ui.dialog.AppBundleBottomSheetDialogFragment
import com.absinthe.libchecker.domain.app.detail.ui.dialog.AppInfoBottomSheetDialogFragment
import com.absinthe.libchecker.domain.app.detail.ui.dialog.AppInformationDialogFragment
import com.absinthe.libchecker.domain.app.detail.ui.dialog.ComponentMenuDialogFragment
import com.absinthe.libchecker.domain.app.detail.ui.dialog.EXTRA_LIB_NAME
import com.absinthe.libchecker.domain.app.detail.ui.dialog.LibDetailDialogFragment
import com.absinthe.libchecker.domain.app.detail.ui.dialog.SignatureDetailBSDFragment
import com.absinthe.libchecker.domain.app.detail.ui.dialog.XposedInfoDialogFragment
import com.absinthe.libchecker.domain.app.detail.ui.view.AppBundleItemView
import com.absinthe.libchecker.domain.app.detail.ui.view.AppPropItemView
import com.absinthe.libchecker.domain.app.detail.ui.view.BundleUpLabelsView
import com.absinthe.libchecker.domain.app.detail.ui.view.DetailsTitleView
import com.absinthe.libchecker.domain.app.detail.ui.view.FeatureLabelView
import com.absinthe.libchecker.domain.app.packageinfo.PrepareApkAnalysisPackageUseCase
import com.absinthe.libchecker.domain.app.packageinfo.deleteApkAnalysisCache
import com.absinthe.libchecker.domain.app.repository.AppDetailSettingsRepository
import com.absinthe.libchecker.domain.app.repository.AppListSettingsRepository
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.domain.statistics.reference.presentation.LibReferenceAppsViewModel
import com.absinthe.libchecker.domain.statistics.reference.ui.LibReferenceActivity
import com.absinthe.libchecker.ui.adapter.AppAdapter
import com.absinthe.libchecker.ui.navigation.launchDetailPage
import com.absinthe.libchecker.ui.navigation.launchLibReferencePage
import com.absinthe.libchecker.utils.apk.font.BundledFontEntry
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.view.app.CheckableChipView
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.tabs.TabLayout
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import kotlin.math.abs
import kotlin.uuid.Uuid
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.androidx.viewmodel.ext.android.getViewModel
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class AppDetailIntentInstrumentedTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val first = "com.android.settings"
  private val second = instrumentation.targetContext.packageName
  private fun detailIntent(name: String) = Intent(instrumentation.targetContext, AppDetailActivity::class.java)
    .putExtra(EXTRA_PACKAGE_NAME, name)

  @Test
  fun advancedMenuKeepsAllOptionsAcrossTabsAndCollapsedTitleOpensActions() {
    val settings = GlobalContext.get().get<AppDetailSettingsRepository>()
    val listSettings = GlobalContext.get().get<AppListSettingsRepository>()
    val originalSort = settings.sortMode
    val originalOptions = listSettings.itemDisplayOptions
    val alarm = "androidx.work.impl.background.systemalarm.SystemAlarmService"
    val work = runBlocking { requireNotNull(GlobalContext.get().get<RuleCatalog>().getRule(alarm, SERVICE, true)) }
    try {
      listSettings.setItemDisplayOptions(originalOptions or AdvancedOptions.SHOW_MARKED_LIB)
      ActivityScenario.launch<AppDetailActivity>(detailIntent(second)).use { scenario ->
        val host = awaitPackage(scenario, second)
        fun menu() = host.supportFragmentManager.findFragmentByTag(ComponentMenuDialogFragment::class.java.name) as? ComponentMenuDialogFragment
        fun checkMenu(tab: Int) {
          selectTab(host, tab)
          instrumentation.runOnMainSync {
            val button = host.findViewById<View>(R.id.advanced_menu)
            assertTrue(button.isShown)
            if (button.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
              assertEquals(0, button.left)
            } else {
              assertEquals((button.parent as View).width, button.right)
            }
            repeat(2) { assertTrue(button.performClick()) }
            assertEquals(1, host.supportFragmentManager.fragments.filterIsInstance<ComponentMenuDialogFragment>().size)
          }
          fun previewOrder(): List<String> {
            val root = menu()?.view as? ViewGroup ?: return emptyList()
            val list = root.descendants.filterIsInstance<RecyclerView>().singleOrNull() ?: return emptyList()
            return (0 until list.childCount).map { index ->
              list.getChildAt(index).findViewById<TextView>(android.R.id.title).text.toString()
            }
          }
          lateinit var originalOrder: List<String>
          lateinit var selected: MaterialButton
          lateinit var grouped: MaterialButton
          awaitUi("Advanced menu should show example rows") {
            menu()?.dialog?.isShowing == true && previewOrder().size in 3..4
          }
          instrumentation.runOnMainSync {
            val sheet = requireNotNull(menu())
            val labels = (sheet.requireView() as ViewGroup).descendants.filterIsInstance<TextView>().filter { it.isShown }.toList()
            assertTrue(labels.any { it.text == host.getString(R.string.detail_component_display) })
            val chips = (sheet.requireView() as ViewGroup).descendants.filterIsInstance<CheckableChipView>().filter { it.isShown }.toList()
            assertEquals(4, chips.size)
            assertTrue(chips.any { it.text == host.getString(R.string.detail_show_process_bar) })
            val choices = labels.filterIsInstance<MaterialButton>().filter { it.text == host.getString(R.string.detail_sort_recognized) || it.text == host.getString(R.string.detail_sort_descending) }
            assertEquals(2, choices.size)
            grouped = labels.filterIsInstance<MaterialButton>().single { it.text == host.getString(R.string.detail_sort_grouped) }
            originalOrder = previewOrder()
            selected = (choices + grouped).single { it.isChecked }
            val other = choices.first { !it.isChecked }
            other.performClick()
            assertTrue(other.isChecked)
            assertTrue(sheet.requireDialog().isShowing)
          }
          awaitUi("Sorting should reorder the preview") {
            val rows = previewOrder()
            rows.size == 3 && originalOrder.containsAll(rows) && rows != originalOrder
          }
          instrumentation.runOnMainSync { grouped.performClick() }
          awaitUi("Grouped preview shows both Jetpack services under one header") {
            val root = menu()?.view as? ViewGroup ?: return@awaitUi false
            grouped.isChecked && previewOrder().size == 4 &&
              root.descendants.filterIsInstance<Chip>().count { it.isShown && it.text == work.label } == 1
          }
          instrumentation.runOnMainSync {
            val sheet = requireNotNull(menu())
            val root = sheet.requireView() as ViewGroup
            val label = root.descendants.filterIsInstance<Chip>().single { it.isShown && it.text == work.label }
            assertTrue(label.performClick())
            val detail = sheet.childFragmentManager.fragments.filterIsInstance<LibDetailDialogFragment>().single()
            assertEquals(work.libName, detail.requireArguments().getString(EXTRA_LIB_NAME))
            assertTrue(detail.requireDialog().isShowing)
            detail.dismissNow()
          }
          instrumentation.runOnMainSync { selected.performClick() }
          awaitUi("Switching back should restore the preview") { previewOrder() == originalOrder }
          instrumentation.runOnMainSync { requireNotNull(menu()).dismissNow() }
        }
        checkMenu(R.string.ref_category_perm)
        checkMenu(R.string.ref_category_activity)
        scenario.onActivity { it.findViewById<AppBarLayout>(R.id.header_layout).setExpanded(false, false) }
        awaitUi("Collapsed title should be clickable") {
          host.findViewById<View>(R.id.collapsed_toolbar_title).let { it.isVisiblyDrawn() && it.isClickable }
        }
        scenario.onActivity {
          val toolbar = it.getToolbar()
          val up = toolbar.children.filterIsInstance<ImageButton>().single { button -> button.isShown && button.drawable === toolbar.navigationIcon }
          val title = it.findViewById<View>(R.id.collapsed_toolbar_title)
          assertFalse("The title ripple must clear the Up button", Rect.intersects(visibleBounds(up), visibleBounds(title)))
          val icon = (title as ViewGroup).descendants.filterIsInstance<ImageView>().single()
          val iconBounds = visibleBounds(icon)
          val upBounds = visibleBounds(up)
          val gap = if (title.layoutDirection == View.LAYOUT_DIRECTION_RTL) upBounds.left - iconBounds.right else iconBounds.left - upBounds.right
          assertTrue("Unexpected navigation target: $upBounds", upBounds.width() in 48.dp..(48.dp + 1))
          assertTrue(upBounds.height() >= 48.dp)
          assertTrue("Unexpected navigation-to-icon gap: $gap px", gap in 8.dp..(8.dp + 1))
          assertTrue(title.paddingEnd >= 12.dp)
          assertTrue(title.performClick())
        }
        awaitUi("Collapsed title should open further operations") {
          host.supportFragmentManager.fragments.filterIsInstance<AppInfoBottomSheetDialogFragment>().any { it.dialog?.isShowing == true }
        }
      }
    } finally {
      settings.setSortMode(originalSort)
      listSettings.setItemDisplayOptions(originalOptions)
    }
  }

  @Test
  fun openMenuRefreshesSharedPreferencesAfterResume() {
    val settings = GlobalContext.get().get<AppDetailSettingsRepository>()
    val list = GlobalContext.get().get<AppListSettingsRepository>()
    val originalProcess = settings.processMode
    val originalSort = settings.sortMode
    val originalOptions = list.itemDisplayOptions
    try {
      ActivityScenario.launch<AppDetailActivity>(detailIntent(second)).use { scenario ->
        awaitPackage(scenario, second)
        lateinit var host: AppDetailActivity
        scenario.onActivity {
          host = it
          it.findViewById<View>(R.id.advanced_menu).performClick()
        }
        fun menu() = host.supportFragmentManager.fragments.filterIsInstance<ComponentMenuDialogFragment>().singleOrNull()
        awaitUi("Menu must be visible before leaving the detail") { menu()?.view?.isShown == true }
        scenario.moveToState(Lifecycle.State.CREATED)
        settings.setProcessMode(!originalProcess)
        settings.setSortMode(if (originalSort == MODE_SORT_BY_LIB) MODE_SORT_BY_SIZE else MODE_SORT_BY_LIB)
        list.setItemDisplayOptions(originalOptions xor AdvancedOptions.MARK_EXPORTED)
        scenario.moveToState(Lifecycle.State.RESUMED)
        scenario.onActivity {
          val root = requireNotNull(menu()).requireView() as ViewGroup
          fun chip(id: Int) = root.descendants.filterIsInstance<CheckableChipView>().single { it.text == it.context.getString(id) }
          val process = chip(R.string.detail_show_process_bar)
          assertEquals(!originalProcess, process.isChecked)
          assertEquals(originalOptions and AdvancedOptions.MARK_EXPORTED == 0, chip(R.string.adv_mark_exported).isChecked)
          val sort = root.descendants.filterIsInstance<MaterialButton>().single { it.text == host.getString(R.string.detail_sort_recognized) }
          assertEquals(originalSort == MODE_SORT_BY_LIB, sort.isChecked)
          process.performClick()
          assertEquals(originalProcess, settings.processMode)
        }
      }
    } finally {
      settings.setProcessMode(originalProcess)
      settings.setSortMode(originalSort)
      list.setItemDisplayOptions(originalOptions)
    }
  }

  @Test
  fun expandedTitleStaysHiddenAfterLeavingBundleMember() {
    ActivityScenario.launch<AppDetailActivity>(detailIntent(second)).use { scenario ->
      val host = awaitPackage(scenario, second)
      awaitUi("Parent must be ready") { host.appBundleOwner?.packageName == second }
      val base = File(instrumentation.targetContext.applicationInfo.sourceDir)
      scenario.onActivity { it.openBundleMember(base, requireNotNull(it.appBundleOwner)) }
      awaitUi("Member must be ready") {
        host.findViewById<DetailsTitleView>(R.id.details_title).appNameView.text.toString() == base.name &&
          host.findViewById<View>(R.id.bundle_up_button)?.isShown == true
      }
      scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
      awaitUi("Parent must be restored") {
        host.findViewById<View>(R.id.bundle_up_button) == null && host.appBundleOwner?.packageName == second &&
          host.findViewById<DetailsTitleView>(R.id.details_title).appNameView.text.toString() != base.name
      }
      scenario.onActivity {
        val title = it.findViewById<View>(R.id.collapsed_toolbar_title)
        assertFalse("Expanded toolbar must not contain a transparent action", title.isShown)
        assertFalse(title.isClickable)
      }
    }
  }

  @Test
  fun bundleMemberUsesTheInstalledDetailAndReturnsToItsParent() {
    val context = instrumentation.targetContext
    val base = File(context.applicationInfo.sourceDir)
    val parentName = "Parent app with a long display name ".repeat(12).trimEnd()
    val parentColor = Color.rgb(11, 173, 219)
    val parentIcon = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888).apply { eraseColor(parentColor) }
    ActivityScenario.launch<AppDetailActivity>(detailIntent(second)).use { scenario ->
      awaitPackage(scenario, second)
      lateinit var host: AppDetailActivity
      scenario.onActivity { host = it }
      awaitUi("The installed package's header must be ready") { host.appBundleOwner?.packageName == second }
      selectTab(host, R.string.ref_category_perm)
      lateinit var installedName: String
      scenario.onActivity {
        installedName = it.findViewById<DetailsTitleView>(R.id.details_title).appNameView.text.toString()
        assertFalse(it.findViewById<View>(R.id.bundle_up_button)?.isShown == true)
        ViewModelProvider(it)[DetailViewModel::class.java].filters.search("INTERNET")
        it.openBundleMember(base, AppBundleOwner(second, parentName, parentIcon))
      }
      awaitUi("The selected file and its package must appear alongside the parent’s Up button") {
        val header = host.findViewById<DetailsTitleView>(R.id.details_title)
        header.appNameView.text.toString() == base.name &&
          header.packageNameView.text.toString() == context.packageName &&
          host.findViewById<TextView>(R.id.bundle_up_label)?.layout != null &&
          host.findViewById<View>(R.id.search)?.isShown == true
      }
      instrumentation.runOnMainSync {
        val model = ViewModelProvider(host)[DetailViewModel::class.java]
        val currentSource = model.requestedPackageSource
        host.openBundleMember(File(instrumentation.context.applicationInfo.sourceDir), AppBundleOwner(first, first, null))
        assertEquals("A member cannot open a nested package", currentSource, model.requestedPackageSource)
        val button = host.findViewById<ViewGroup>(R.id.bundle_up_button)
        val label = button.findViewById<TextView>(R.id.bundle_up_label)
        val icon = button.findViewById<ImageView>(R.id.bundle_up_icon)
        val search = host.findViewById<View>(R.id.search)
        val hasUpArrow = button.descendants.filterIsInstance<ImageView>().any { it !== icon && it.isShown && it.drawable != null }
        assertTrue("The Up arrow should share the button with the owner icon and name", hasUpArrow)
        assertEquals(parentName, label.text.toString())
        assertTrue("Long names should ellipsize within the button", label.layout.getEllipsisCount(0) > 0)
        val actualIcon = requireNotNull(icon.drawable).toBitmap(24, 24)
        assertEquals("The Up button should show the parent icon", parentColor, actualIcon.getPixel(12, 12))
        val node = button.createAccessibilityNodeInfo()
        assertEquals(Button::class.java.name, node.className.toString())
        assertEquals(host.getString(R.string.bundle_navigate_up, parentName), node.contentDescription.toString())
        assertTrue(node.isClickable)
        assertFalse(icon.isImportantForAccessibility)
        assertFalse(label.isImportantForAccessibility)
        val buttonBounds = Rect()
        val searchBounds = Rect()
        assertTrue(button.getGlobalVisibleRect(buttonBounds))
        assertTrue(search.getGlobalVisibleRect(searchBounds))
        assertTrue(search.isClickable)
        assertFalse("The long parent label must leave Search visible", Rect.intersects(buttonBounds, searchBounds))
        assertFalse(button.findViewById<View>(R.id.bundle_up_split_label).isVisiblyDrawn())
        assertReversibleCollapse(button.findViewById(R.id.bundle_up_labels))
        host.findViewById<AppBarLayout>(R.id.header_layout).setExpanded(false, false)
      }
      awaitUi("Collapsing the header should move the filename into the Up button") {
        host.findViewById<View>(R.id.bundle_up_split_label).let { it.isVisiblyDrawn() && it.alpha >= 0.99f }
      }
      instrumentation.runOnMainSync {
        val button = host.findViewById<ViewGroup>(R.id.bundle_up_button)
        val label = button.findViewById<TextView>(R.id.bundle_up_label)
        val split = button.findViewById<TextView>(R.id.bundle_up_split_label)
        val icon = button.findViewById<ImageView>(R.id.bundle_up_icon)
        val ownerBounds = visibleBounds(label)
        val splitBounds = visibleBounds(split)
        assertEquals(parentName, label.text.toString())
        assertEquals(base.name, split.text.toString())
        assertTrue("Owner name must be above the filename", ownerBounds.bottom <= splitBounds.top + 1)
        assertEquals(
          "The two text lines should be vertically centered next to the icon",
          visibleBounds(icon).exactCenterY(),
          (ownerBounds.top + splitBounds.bottom) / 2f,
          host.resources.displayMetrics.density
        )
        assertFalse(host.findViewById<View>(R.id.collapsed_toolbar_title).isShown)
        assertFalse(host.hasToolbarAction(AppDetailToolbarAction.COMPARE))
        val search = host.findViewById<View>(R.id.search)
        assertFalse(Rect.intersects(visibleBounds(button), visibleBounds(search)))
        assertTrue(search.performClick())
        assertTrue(host.getToolbar().hasExpandedActionView())
        host.getToolbar().collapseActionView()
        host.findViewById<AppBarLayout>(R.id.header_layout).setExpanded(true, false)
      }
      awaitUi("Expanding again should restore the one-line parent button") {
        !host.findViewById<View>(R.id.bundle_up_split_label).isVisiblyDrawn()
      }
      instrumentation.runOnMainSync {
        val label = host.findViewById<TextView>(R.id.bundle_up_label)
        val icon = host.findViewById<ImageView>(R.id.bundle_up_icon)
        assertEquals(parentName, label.text.toString())
        assertEquals(visibleBounds(icon).exactCenterY(), visibleBounds(label).exactCenterY(), host.resources.displayMetrics.density)
        assertFalse(host.hasToolbarAction(AppDetailToolbarAction.COMPARE))
        tapLabel(host.window.decorView as ViewGroup, label)
      }
      awaitUi("Tapping the Up label must restore the installed app header in the same activity") {
        host.lifecycle.currentState == Lifecycle.State.RESUMED && host.findViewById<View>(R.id.bundle_up_button)?.isShown != true &&
          host.findViewById<DetailsTitleView>(R.id.details_title).appNameView.text.toString() == installedName
      }
      awaitPackage(scenario, second)
      awaitUi("Returning from the split must retain the parent's Permissions tab") { isSelectedTab(host, R.string.ref_category_perm) }
      scenario.onActivity {
        assertSame(host, it)
        assertEquals("INTERNET", (it.getToolbar().menu.findItem(R.id.search).actionView as SearchView).query.toString())
      }
    }
    assertTrue(base.isFile)
  }

  @Test
  fun returningFromArchiveMemberRestoresTheOpenBundleSheet() {
    val directory = File("/data/local/tmp/lc-archive-navigation-${Uuid.random()}")
    fun shell(command: String) {
      ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
    }
    shell("mkdir -m 755 ${directory.path}")
    try {
      val asset = "assets/archive-header-versions.zip"
      shell("unzip -o -d ${directory.path} ${instrumentation.context.applicationInfo.sourceDir} $asset")
      shell("unzip -o -d ${directory.path} ${File(directory, asset).path} first.apks")
      val file = File(directory, "first.apks")
      shell("chmod 644 ${file.path}")
      withOrdinaryArchive(file) { scenario ->
        lateinit var host: ApkDetailActivity
        scenario.onActivity { host = it }
        awaitUi("The APKS header must finish loading before opening the bundle") { host.appBundleOwner?.label == "Archive Red" }
        selectTab(host, R.string.ref_category_signatures)
        val tag = AppBundleBottomSheetDialogFragment::class.java.name
        fun rows(): List<AppBundleItemView> {
          val sheet = host.supportFragmentManager.findFragmentByTag(tag) as? AppBundleBottomSheetDialogFragment ?: return emptyList()
          if (sheet.view?.isShown != true) return emptyList()
          return sheet.root.descendants.filterIsInstance<AppBundleItemView>().filter { it.isShown && it.isClickable }.toList()
        }
        fun showsMember(): Boolean {
          return host.lifecycle.currentState == Lifecycle.State.RESUMED &&
            host.findViewById<DetailsTitleView>(R.id.details_title).appNameView.text.toString() == "split_feature.apk" &&
            host.findViewById<TextView>(R.id.bundle_up_label)?.text.toString() == "Archive Red" &&
            host.findViewById<View>(R.id.bundle_up_button)?.isShown == true
        }
        scenario.onActivity { FeaturesDialog.showSplitApksDialog(it, ViewModelProvider(it)[DetailViewModel::class.java].loadedPackageSource) }
        awaitUi("The APKS sheet must display both files") { rows().size == 2 }
        fun sheetBehavior() = ((host.supportFragmentManager.findFragmentByTag(tag) as AppBundleBottomSheetDialogFragment).requireDialog() as BottomSheetDialog).behavior
        scenario.onActivity { sheetBehavior().state = BottomSheetBehavior.STATE_EXPANDED }
        awaitUi("The original APKS sheet must be expanded") { sheetBehavior().state == BottomSheetBehavior.STATE_EXPANDED }
        lateinit var originalRows: List<String>
        lateinit var parentFile: File
        lateinit var stagedBase: File
        lateinit var stagedSplit: File
        fun currentFile() = File(checkNotNull(ViewModelProvider(host)[DetailViewModel::class.java].apkAnalysisPath))
        scenario.onActivity {
          originalRows = rows().map { it.contentDescription.toString() }
          parentFile = currentFile()
          val app = requireNotNull(ViewModelProvider(host)[DetailViewModel::class.java].packageInfo.applicationInfo)
          stagedBase = File(app.sourceDir)
          stagedSplit = File(app.splitSourceDirs.orEmpty().single())
        }
        repeat(3) { visit ->
          scenario.onActivity {
            assertSame(host, it)
            assertTrue(rows().single { row -> row.contentDescription.toString().contains("split_feature.apk") }.performClick())
          }
          awaitUi("The selected split must appear in the current archive detail", ::showsMember)
          val memberFiles = mutableSetOf<File>()
          scenario.onActivity { memberFiles += currentFile() }
          if (visit == 1) {
            scenario.recreate()
            scenario.onActivity { host = it }
            awaitUi("Recreation must retain the selected split and its parent", ::showsMember)
            scenario.onActivity { memberFiles += currentFile() }
          }
          when (visit) {
            1 -> {
              assertEquals(1, host.contentResolver.delete(requireNotNull(host.intent.data), null, null))
              assertTrue("Simulate eviction of just the split", stagedSplit.delete())
            }

            2 -> assertTrue("Simulate eviction of just the base", stagedBase.delete())
          }
          scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
          awaitUi("Back must restore the archive and the original file list in the same activity") {
            host.lifecycle.currentState == Lifecycle.State.RESUMED && host.findViewById<View>(R.id.bundle_up_button)?.isShown != true &&
              host.appBundleOwner?.label == "Archive Red" && rows().map { it.contentDescription.toString() } == originalRows
          }
          awaitUi("The APKS parent must keep its Signatures tab and expanded sheet") {
            isSelectedTab(host, R.string.ref_category_signatures) && sheetBehavior().state == BottomSheetBehavior.STATE_EXPANDED
          }
          scenario.onActivity {
            assertEquals("Returning must reuse the prepared APKS", parentFile, currentFile())
            assertTrue(parentFile.isFile)
            assertTrue("Restore both staged APKs using the retained archive", stagedBase.isFile && stagedSplit.isFile)
          }
          awaitUi("Each temporary member copy must be released") { memberFiles.none(File::exists) }
        }
        assertTrue("Evict the prepared split before reattaching", stagedSplit.delete())
        scenario.recreate()
        scenario.onActivity { host = it }
        awaitUi("Recreation must rebuild the split and restore the parent page without the provider") {
          stagedSplit.isFile && host.appBundleOwner?.label == "Archive Red" && rows().map { it.contentDescription.toString() } == originalRows &&
            isSelectedTab(host, R.string.ref_category_signatures) && sheetBehavior().state == BottomSheetBehavior.STATE_EXPANDED
        }
        scenario.onActivity { assertEquals(parentFile, currentFile()) }
      }
    } finally {
      shell("rm -rf ${directory.path}")
    }
  }

  @Test
  @SdkSuppress(minSdkVersion = 29)
  fun recreationResolvesStaleMemberAgainstItsParentAndFallsBackWhenMissing() {
    val base = File(instrumentation.targetContext.applicationInfo.sourceDir)
    ActivityScenario.launch<AppDetailActivity>(detailIntent(second)).use { scenario ->
      var host = awaitPackage(scenario, second)
      awaitUi("The installed parent must have a header") { host.appBundleOwner != null }
      selectTab(host, R.string.ref_category_perm)
      scenario.onActivity { it.openBundleMember(base, requireNotNull(it.appBundleOwner)) }
      awaitUi("Open the member before replacing its saved path") {
        host.findViewById<View>(R.id.bundle_up_button)?.isShown == true &&
          ViewModelProvider(host)[DetailViewModel::class.java].isPackageInfoAvailable()
      }
      lateinit var ownerLabel: String
      scenario.onActivity { ownerLabel = it.findViewById<TextView>(R.id.bundle_up_label).text.toString() }
      scenario.onActivity { ViewModelProvider(it)[DetailViewModel::class.java].filters.search("INTERNET") }

      fun recreateWithStalePath(name: String) {
        // A lost cache or moved install leaves a saved member path that no live session owns.
        scenario.onActivity { activity ->
          activity.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPostSaveInstanceState(activity: Activity, outState: Bundle) {
              outState.putParcelable("detail_bundle_member", BundleMemberSelection("/missing/$name", "stale owner", null))
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
          })
        }
        scenario.recreate()
        scenario.onActivity { host = it }
      }

      recreateWithStalePath(base.name)
      awaitUi("Restore the member by name using the current installation and its saved filters") {
        val model = ViewModelProvider(host)[DetailViewModel::class.java]
        val search = host.getToolbar().menu.findItem(R.id.search)
        model.loadedPackageSource == Uri.fromFile(base).toString() && model.filters.state.value.query == "INTERNET" &&
          search?.isActionViewExpanded == true && (search.actionView as SearchView).query.toString() == "INTERNET"
      }
      // Toolbar detaches the parent button while the search action is expanded.
      scenario.onActivity { it.getToolbar().collapseActionView() }
      awaitUi("The restored member must show its current parent after closing search") {
        ViewModelProvider(host)[DetailViewModel::class.java].loadedPackageSource == Uri.fromFile(base).toString() &&
          host.findViewById<View>(R.id.bundle_up_button)?.isShown == true &&
          host.findViewById<TextView>(R.id.bundle_up_label)?.text?.toString() == ownerLabel
      }
      recreateWithStalePath("removed-split.apk")
      awaitUi("An absent split must leave the parent at its saved page") {
        ViewModelProvider(host)[DetailViewModel::class.java].loadedPackageSource == second &&
          host.findViewById<View>(R.id.bundle_up_button)?.isShown != true && isSelectedTab(host, R.string.ref_category_perm)
      }
    }
  }

  @Test
  fun installedBundleRestoresItsScrolledSheetAfterRecreation() {
    val apps = instrumentation.targetContext.packageManager.getInstalledApplications(0)
    val owner = requireNotNull(apps.maxByOrNull { it.splitSourceDirs.orEmpty().size })
    assumeTrue("Requires an installed bundle with enough files to scroll", owner.splitSourceDirs.orEmpty().size >= 10)
    ActivityScenario.launch<AppDetailActivity>(detailIntent(owner.packageName)).use { scenario ->
      lateinit var host: AppDetailActivity
      scenario.onActivity { host = it }
      awaitPackage(scenario, owner.packageName)
      selectTab(host, R.string.ref_category_perm)
      fun sheet() = host.supportFragmentManager.findFragmentByTag(AppBundleBottomSheetDialogFragment::class.java.name) as? AppBundleBottomSheetDialogFragment
      fun list() = sheet()?.view?.let { (it as ViewGroup).descendants.filterIsInstance<RecyclerView>().single() }
      fun layout() = list()?.layoutManager as? LinearLayoutManager
      fun behavior() = (sheet()?.dialog as? BottomSheetDialog)?.behavior
      fun anchor(): Pair<Int, Int>? {
        val manager = layout() ?: return null
        val index = manager.findFirstVisibleItemPosition()
        val row = manager.findViewByPosition(index) ?: return null
        return index to manager.getDecoratedTop(row) - manager.paddingTop
      }
      scenario.onActivity { FeaturesDialog.showSplitApksDialog(it, ViewModelProvider(it)[DetailViewModel::class.java].loadedPackageSource) }
      awaitUi("The installed bundle must show its list") { (layout()?.itemCount ?: 0) > 10 }
      scenario.onActivity { requireNotNull(behavior()).state = BottomSheetBehavior.STATE_EXPANDED }
      awaitUi("The sheet must expand before scrolling") { behavior()?.state == BottomSheetBehavior.STATE_EXPANDED }
      scenario.onActivity { requireNotNull(layout()).scrollToPositionWithOffset(5, -10) }
      awaitUi("Scroll past the chart to a partially visible APK row") { (anchor()?.first ?: 0) > 0 }
      lateinit var original: Pair<Int, Int>
      scenario.onActivity {
        original = requireNotNull(anchor())
        val row = requireNotNull(list()).descendants.filterIsInstance<AppBundleItemView>().first { view -> view.isShown && view.isClickable }
        assertTrue(row.performClick())
      }
      fun isMember() = host.findViewById<View>(R.id.bundle_up_button)?.isShown == true && ViewModelProvider(host)[DetailViewModel::class.java].isPackageInfoAvailable()
      awaitUi("The tapped file must open before recreation", ::isMember)
      scenario.recreate()
      scenario.onActivity { host = it }
      awaitUi("Restore the selected file", ::isMember)
      scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
      awaitUi("Back must reopen the expanded sheet with its files") {
        behavior()?.state == BottomSheetBehavior.STATE_EXPANDED && anchor() != null
      }
      awaitUi("The reopened sheet must retain the first row and pixel offset $original") {
        anchor() == original && list()?.isLayoutRequested == false
      }
      scenario.onActivity { sheet()?.dismissNow() }
      awaitUi("Closing the restored sheet must reveal the original parent tab") { isSelectedTab(host, R.string.ref_category_perm) }
    }
  }

  @Test
  fun referenceNavigationReusesDetailAndReleasesMemberPages() {
    val context = instrumentation.targetContext
    val apps = context.packageManager.getInstalledApplications(0)
    val owner = apps.firstOrNull { app -> app.packageName != first && app.splitSourceDirs.orEmpty().any { File(it).canRead() } }
      ?: context.applicationInfo
    val file = owner.splitSourceDirs.orEmpty().map(::File).filter(File::canRead).minByOrNull(File::length) ?: File(owner.sourceDir)
    val ownerName = owner.packageName
    ActivityScenario.launch<AppDetailActivity>(detailIntent(ownerName)).use { scenario ->
      lateinit var host: AppDetailActivity
      lateinit var model: DetailViewModel
      scenario.onActivity {
        host = it
        model = ViewModelProvider(it)[DetailViewModel::class.java]
      }
      fun pages() = host.supportFragmentManager.fragments.filterIsInstance<BaseDetailFragment<*>>()
      awaitPackage(scenario, ownerName)
      awaitUi("The installed app must be ready to open its bundle") { host.appBundleOwner?.packageName == ownerName }
      lateinit var ownerLabel: String
      scenario.onActivity {
        val bundleOwner = requireNotNull(it.appBundleOwner)
        ownerLabel = bundleOwner.label
        model.filters.search("parent")
        it.openBundleMember(file, bundleOwner)
      }
      repeat(3) {
        awaitUi("The bundle member must load its pages before leaving for references") {
          model.isApk && host.findViewById<View>(R.id.bundle_up_button)?.isShown == true &&
            host.findViewById<DetailsTitleView>(R.id.details_title).appNameView.text.toString() == file.name && pages().any { it.isResumed }
        }
        lateinit var memberPages: List<BaseDetailFragment<*>>
        scenario.onActivity {
          memberPages = pages()
          model.filters.search("member")
        }
        selectReferencedApp(host, first)
        awaitUi("Selecting the next app must resume the original detail with only that app's pages") {
          val currentPages = pages()
          host.findViewById<View>(R.id.bundle_up_button)?.isShown != true &&
            currentPages.any { it.isResumed } && currentPages.all { it.arguments?.getString(EXTRA_PACKAGE_NAME) == first } &&
            currentPages.none(memberPages::contains)
        }
        scenario.onActivity {
          assertSame(host, it)
          assertEquals(first, it.intent.getStringExtra(EXTRA_PACKAGE_NAME))
          val tags = pages().map { page -> page.tag }
          assertEquals("Each detail tab must own at most one added fragment", tags.distinct().size, tags.size)
          val toolbar = it.getToolbar()
          val up = toolbar.children.filterIsInstance<ImageButton>().single { button -> button.isShown && button.drawable === toolbar.navigationIcon }
          assertTrue("The referenced app's Up button should return to the split", up.performClick())
        }
        awaitUi("Toolbar Up must restore the original split, including its owner") {
          model.isApk && host.findViewById<View>(R.id.bundle_up_button)?.isShown == true &&
            host.findViewById<TextView>(R.id.bundle_up_label)?.text.toString() == ownerLabel &&
            host.findViewById<DetailsTitleView>(R.id.details_title).appNameView.text.toString() == file.name
        }
        scenario.onActivity {
          assertEquals("member", model.filters.state.value.query)
          it.getToolbar().collapseActionView()
        }
      }
      scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
      awaitReturnedDetail(host, ownerName)
      scenario.onActivity { assertEquals("parent", model.filters.state.value.query) }
    }
  }

  @Test
  fun permissionMenuOpensScannedReferenceAndReturnsToFilteredSource() {
    ActivityScenario.launch<AppDetailActivity>(detailIntent(first)).use { scenario ->
      awaitPackage(scenario, first)
      lateinit var host: AppDetailActivity
      scenario.onActivity { host = it }
      selectTab(host, R.string.ref_category_perm)
      scenario.onActivity {
        val search = it.getToolbar().menu.findItem(R.id.search)
        search.expandActionView()
        (search.actionView as SearchView).apply {
          setQuery("INTERNET", false)
          clearFocus()
        }
      }
      val monitor = instrumentation.addMonitor(LibReferenceActivity::class.java.name, null, false)
      var opened: LibReferenceActivity? = null
      try {
        awaitUi("The Internet permission must be visible in the filtered list") {
          host.findViewById<ViewGroup>(android.R.id.content).descendants.filterIsInstance<RecyclerView>()
            .filter { it.isShown }.any { list ->
              val label = list.descendants.filterIsInstance<TextView>().firstOrNull {
                it.isShown && it.text.contains("INTERNET")
              } ?: return@any false
              val row = list.findContainingItemView(label) ?: return@any false
              if (!row.isLongClickable || !row.isEnabled || !row.getGlobalVisibleRect(Rect())) return@any false
              assertTrue("Internet permission long click rejected", row.performLongClick())
              true
            }
        }
        clickMenuItem(host.getString(R.string.tab_lib_reference_statistics))
        val reference = requireNotNull(instrumentation.waitForMonitorWithTimeout(monitor, 15_000) as? LibReferenceActivity)
        opened = reference
        clickScannedPermissionTarget(reference)
        awaitReturnedDetail(host, second)
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        awaitReturnedDetail(host, first)
        awaitUi("Back must restore the permission search") {
          isSelectedTab(host, R.string.ref_category_perm) &&
            ViewModelProvider(host)[DetailViewModel::class.java].filters.state.value.query == "INTERNET"
        }
      } finally {
        instrumentation.removeMonitor(monitor)
        instrumentation.runOnMainSync { opened?.takeUnless { it.isDestroyed || it.isFinishing }?.finish() }
      }
    }
  }

  private fun clickScannedPermissionTarget(reference: LibReferenceActivity) {
    // One budget across scan, submission and layout. Never replay a click on a later poll.
    val deadline = SystemClock.elapsedRealtime() + 30_000
    var detail = "no state"
    fun waitFor(stage: String, ready: () -> Boolean) {
      try {
        awaitUiState("Permission reference: $stage", (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1)) {
          check(!reference.isFinishing && !reference.isDestroyed) { "Reference closed during $stage" }
          ready()
        }
      } catch (failure: AssertionError) {
        throw AssertionError("$stage: $detail; " + failure.message, failure)
      }
    }

    fun result(): LibReferenceAppsViewModel.State.Ready? {
      val state = reference.getViewModel<LibReferenceAppsViewModel>().uiState.value
      check(state !is LibReferenceAppsViewModel.State.Failed) { "Permission reference scan failed" }
      detail = "scan=" + state?.javaClass?.simpleName
      return state as? LibReferenceAppsViewModel.State.Ready
    }
    waitFor("scan ready") {
      reference.lifecycle.currentState == Lifecycle.State.RESUMED && result() != null
    }
    waitFor("scanned package $second") {
      val ready = result() ?: return@waitFor false
      assertEquals(PERMISSION, ready.query.type)
      assertEquals("android.permission.INTERNET", ready.query.name)
      detail = "matches=" + ready.apps.items.size
      ready.apps.items.any { it.packageName == second }
    }
    fun committedIndex(): Int {
      val list = reference.binding.list
      val adapter = list.adapter as? AppAdapter ?: return -1
      val index = adapter.data.indexOfFirst { it.packageName == second }
      detail = "adapter=" + adapter.itemCount + " index=$index pending=" + list.hasPendingAdapterUpdates()
      return index
    }
    waitFor("adapter submission") { committedIndex() >= 0 }
    var requested = RecyclerView.NO_POSITION
    waitFor("visible clickable row") {
      val list = reference.binding.list
      val index = committedIndex()
      if (index < 0 || !list.isShown || list.isComputingLayout || list.hasPendingAdapterUpdates()) return@waitFor false
      val holder = list.findViewHolderForAdapterPosition(index)
      val row = holder?.itemView
      if (row == null || !row.isShown || !row.getGlobalVisibleRect(Rect())) {
        if (requested != index) {
          requested = index
          list.scrollToPosition(index)
        }
        return@waitFor false
      }
      if (holder.bindingAdapterPosition != index || !row.isEnabled || !row.isClickable) return@waitFor false
      assertTrue("Scanned reference click rejected", row.performClick())
      true
    }
  }

  private fun clickMenuItem(text: String) {
    awaitUi("No actionable row for $text") {
      WindowInspectorCompat.getGlobalWindowViews().asSequence()
        .filterIsInstance<ViewGroup>()
        .flatMap { it.descendants.filterIsInstance<ListView>() }
        .any { menu ->
          val row = menu.children.filterIsInstance<TextView>().firstOrNull {
            it.isShown && it.isEnabled && it.text.toString() == text && it.getGlobalVisibleRect(Rect())
          } ?: return@any false
          val position = menu.getPositionForView(row)
          if (position < 0 || !menu.adapter.isEnabled(position)) return@any false
          assertTrue("Reference menu click rejected", menu.performItemClick(row, position, menu.getItemIdAtPosition(position)))
          true
        }
    }
  }

  @Test
  fun backReturnsToTheAppThatOpenedReferences() {
    ActivityScenario.launch<AppDetailActivity>(detailIntent(second)).use { scenario ->
      val host = awaitPackage(scenario, second)
      selectTab(host, R.string.ref_category_perm)
      selectReferencedApp(host, first)
      selectTab(host, R.string.ref_category_signatures)
      scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
      awaitReturnedDetail(host, second)
      awaitUi("Back must restore the source app's Permissions tab") { isSelectedTab(host, R.string.ref_category_perm) }
      scenario.onActivity { assertSame("Back must reuse the same detail host", host, it) }
    }
  }

  @Test
  fun recreationReattachesButExplicitReloadStartsANewAnalysis() {
    ActivityScenario.launch<AppDetailActivity>(detailIntent(second)).use { scenario ->
      awaitPackage(scenario, second)
      var id = -1L
      lateinit var original: PackageInfo
      lateinit var content: DetailContentState
      lateinit var features: DetailFeatureState
      scenario.onActivity {
        val model = ViewModelProvider(it)[DetailViewModel::class.java]
        id = model.analysisId
        original = model.packageInfo
        content = model.contentState
        features = model.featureState
      }
      scenario.recreate()
      val recreated = awaitPackage(scenario, second)
      scenario.onActivity {
        val model = ViewModelProvider(it)[DetailViewModel::class.java]
        assertEquals(id, model.analysisId)
        assertSame(original, model.packageInfo)
        assertSame(content, model.contentState)
        assertSame(features, model.featureState)
        // Even a fast negative lookup must not finish the host mid-navigation.
        model.loadAppDetailPackage(second)
        model.loadAppDetailPackage("missing.libchecker.test")
        assertFalse(it.isFinishing)
        model.loadAppDetailPackage(second)
        assertEquals(id + 3, model.analysisId)
        assertFalse(content === model.contentState)
        assertFalse(features === model.featureState)
      }
      assertSame(recreated, awaitPackage(scenario, second))
    }
  }

  @Test
  fun recreationPreservesNestedReferenceHistory() {
    ActivityScenario.launch<AppDetailActivity>(detailIntent(second)).use { scenario ->
      var host = awaitPackage(scenario, second)
      scenario.onActivity {
        val item = it.getToolbar().menu.findItem(R.id.search)
        item.expandActionView()
        (item.actionView as SearchView).setQuery("INTERNET", false)
      }
      selectReferencedApp(host, first)
      awaitUi("The destination must consume its own reference without inheriting the source search") {
        val model = ViewModelProvider(host)[DetailViewModel::class.java]
        model.filters.state.value.query.isEmpty() && model.tabs.state.value.navigation.highlights[PERMISSION] == "android.permission.INTERNET"
      }
      selectReferencedApp(host, "android")
      scenario.recreate()
      host = awaitPackage(scenario, "android")
      scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
      awaitReturnedDetail(host, first)
      scenario.onActivity {
        val navigation = ViewModelProvider(it)[DetailViewModel::class.java].tabs.state.value.navigation
        assertEquals("android.permission.INTERNET", navigation.highlights[PERMISSION])
        assertNull(navigation.pending)
        it.onBackPressedDispatcher.onBackPressed()
      }
      awaitReturnedDetail(host, second)
      scenario.onActivity {
        assertTrue(it.getToolbar().hasExpandedActionView())
        assertEquals("INTERNET", (it.getToolbar().menu.findItem(R.id.search).actionView as SearchView).query.toString())
      }
    }
  }

  @Test
  fun unrelatedDetailRequestClearsReferenceHistory() {
    ActivityScenario.launch<AppDetailActivity>(detailIntent(second)).use { scenario ->
      val host = awaitPackage(scenario, second)
      selectReferencedApp(host, first)
      scenario.onActivity {
        assertTrue(it.findViewById<View>(R.id.search).performClick())
        assertTrue(it.getToolbar().hasExpandedActionView())
        (it.getToolbar().menu.findItem(R.id.search).actionView as SearchView).setQuery("old search", false)
        it.startActivity(detailIntent("android"))
      }
      awaitPackage(scenario, "android")
      scenario.onActivity {
        assertFalse("The new request must dismiss the old search field", it.getToolbar().hasExpandedActionView())
        assertFalse(it.findViewById<View>(R.id.bundle_up_button)?.isShown == true)
        it.onBackPressedDispatcher.onBackPressed()
      }
      awaitUi("An independent detail request must discard the previous reference history") { host.isDestroyed }
    }
  }

  private fun selectTab(host: BaseAppDetailActivity, titleRes: Int) {
    val title = host.getString(titleRes)
    fun tab(): TabLayout.Tab? {
      val tabs = host.findViewById<TabLayout>(R.id.tab_layout)
      return (0 until tabs.tabCount).mapNotNull(tabs::getTabAt).firstOrNull { it.text == title }
    }
    // Set up the page without a smooth scroll while the outgoing sheet closes.
    // The real mediator must still select the matching tab and publish the page.
    awaitUi("The $title tab must be available") {
      val target = tab() ?: return@awaitUi false
      val pager = host.findViewById<ViewPager2>(R.id.viewpager)
      if (!pager.isLaidOut || pager.scrollState != ViewPager2.SCROLL_STATE_IDLE) return@awaitUi false
      if (target.position !in 0 until (pager.adapter?.itemCount ?: 0)) return@awaitUi false
      pager.setCurrentItem(target.position, false)
      true
    }
    awaitUi("The $title tab must be selected") { isSelectedTab(host, titleRes) }
  }

  private fun isSelectedTab(host: BaseAppDetailActivity, titleRes: Int): Boolean {
    val tabs = host.findViewById<TabLayout>(R.id.tab_layout)
    val pager = host.findViewById<ViewPager2>(R.id.viewpager)
    return tabs.getTabAt(tabs.selectedTabPosition)?.text == host.getString(titleRes) &&
      pager.currentItem == tabs.selectedTabPosition && pager.scrollState == ViewPager2.SCROLL_STATE_IDLE
  }

  private fun selectReferencedApp(host: AppDetailActivity, destination: String) {
    val permission = "android.permission.INTERNET"
    val monitor = instrumentation.addMonitor(LibReferenceActivity::class.java.name, null, false)
    var openedReference: LibReferenceActivity? = null
    try {
      instrumentation.runOnMainSync { host.launchLibReferencePage(permission, null, PERMISSION, arrayOf(destination)) }
      val reference = instrumentation.waitForMonitorWithTimeout(monitor, 10_000) as LibReferenceActivity
      openedReference = reference
      awaitUi("The app's references screen must become active") { reference.lifecycle.currentState == Lifecycle.State.RESUMED }
      val item = LCItem(destination, destination, "1", 1, 0, 0, false, 0, 0, 35, 0)
      instrumentation.runOnMainSync { reference.launchDetailPage(item, permission, PERMISSION, forceDetail = true) }
      awaitUi("Selecting a referenced app must show its detail in the original host") {
        val model = ViewModelProvider(host)[DetailViewModel::class.java]
        reference.isDestroyed && host.lifecycle.currentState == Lifecycle.State.RESUMED &&
          !model.isApk && model.isPackageInfoAvailable() && model.packageName() == destination &&
          host.findViewById<DetailsTitleView>(R.id.details_title).packageNameView.text.toString() == destination
      }
    } finally {
      instrumentation.removeMonitor(monitor)
      instrumentation.runOnMainSync { openedReference?.takeUnless { it.isDestroyed }?.finish() }
    }
  }

  private fun awaitReturnedDetail(host: AppDetailActivity, packageName: String) {
    awaitUi("Detail navigation must resume the host showing $packageName") {
      if (host.isFinishing || host.isDestroyed) return@awaitUi true
      host.lifecycle.currentState == Lifecycle.State.RESUMED &&
        !ViewModelProvider(host)[DetailViewModel::class.java].isApk &&
        host.findViewById<DetailsTitleView>(R.id.details_title).packageNameView.text.toString() == packageName
    }
    instrumentation.runOnMainSync {
      assertFalse("Back from a referenced app closed the detail host instead of restoring $packageName", host.isFinishing || host.isDestroyed)
    }
  }

  @Test
  fun apkSignaturesOpenIndependentlyOfTheInstalledDetail() {
    ActivityScenario.launch<AppDetailActivity>(detailIntent(second)).use { installed ->
      lateinit var parent: AppDetailActivity
      installed.onActivity { parent = it }
      val installedPage = signaturePage(parent)
      installed.onActivity { openCertificate(installedPage) }
      val monitor = instrumentation.addMonitor(ApkDetailActivity::class.java.name, null, false)
      try {
        installed.onActivity {
          it.startActivity(
            Intent(it, ApkDetailActivity::class.java)
              .setAction(Intent.ACTION_SEND)
              .setType("application/vnd.android.package-archive")
              .putExtra(Intent.EXTRA_STREAM, Uri.fromFile(File(it.applicationInfo.sourceDir)))
          )
        }
        val host = instrumentation.waitForMonitorWithTimeout(monitor, 10_000) as ApkDetailActivity
        try {
          val page = signaturePage(host)
          instrumentation.runOnMainSync { openCertificate(page) }
        } finally {
          instrumentation.runOnMainSync { host.finish() }
        }
      } finally {
        instrumentation.removeMonitor(monitor)
      }
      awaitUi("The installed detail must resume") { parent.lifecycle.currentState == Lifecycle.State.RESUMED }
      installed.onActivity {
        assertTrue(installedPage.childFragmentManager.fragments.filterIsInstance<SignatureDetailBSDFragment>().single().requireDialog().isShowing)
      }
    }
  }

  @Test
  fun apkSignatureCanReopenImmediatelyAfterDismissal() {
    withOrdinaryArchive(File(instrumentation.targetContext.applicationInfo.sourceDir)) { archive ->
      lateinit var host: ApkDetailActivity
      archive.onActivity { host = it }
      val page = signaturePage(host)
      archive.onActivity {
        val sheet = openCertificate(page)
        assertTrue(page.getRecyclerView().findViewHolderForAdapterPosition(0)!!.itemView.performClick())
        page.childFragmentManager.executePendingTransactions()
        assertEquals(listOf(sheet), page.childFragmentManager.fragments.filterIsInstance<SignatureDetailBSDFragment>())
        sheet.dismissNow()
        openCertificate(page)
      }
    }
  }

  private fun signaturePage(host: BaseAppDetailActivity): BaseDetailFragment<*> {
    selectTab(host, R.string.ref_category_signatures)
    lateinit var page: BaseDetailFragment<*>
    awaitUi("The signature tab must display a certificate") {
      page = host.supportFragmentManager.fragments.filterIsInstance<BaseDetailFragment<*>>()
        .singleOrNull { it.isResumed && it.arguments?.getInt(EXTRA_TYPE) == SIGNATURES } ?: return@awaitUi false
      val list = page.getRecyclerView()
      (list.adapter as? LibStringAdapter)?.data?.firstOrNull()?.item?.source?.isNotEmpty() == true &&
        list.findViewHolderForAdapterPosition(0)?.itemView?.isShown == true
    }
    return page
  }

  private fun openCertificate(page: BaseDetailFragment<*>): SignatureDetailBSDFragment {
    val row = requireNotNull(page.getRecyclerView().findViewHolderForAdapterPosition(0)).itemView
    assertTrue(row.performClick())
    val manager = page.childFragmentManager
    manager.executePendingTransactions()
    val sheet = manager.fragments.filterIsInstance<SignatureDetailBSDFragment>().singleOrNull()
    assertTrue("A certificate tap must show exactly one signature sheet in this page", sheet?.dialog?.isShowing == true)
    return requireNotNull(sheet)
  }

  @Test
  fun ordinaryApkKeepsCompareWithInstalledApp() {
    withOrdinaryArchive(File(instrumentation.targetContext.applicationInfo.sourceDir)) { scenario ->
      lateinit var archive: ApkDetailActivity
      scenario.onActivity { archive = it }
      awaitUi("Opening the same APK through the regular file entry must offer comparison") {
        archive.hasToolbarAction(AppDetailToolbarAction.COMPARE) && archive.findViewById<View>(R.id.bundle_up_button)?.isShown != true
      }
    }
  }

  private fun withOrdinaryArchive(file: File, checkArchive: (ActivityScenario<ApkDetailActivity>) -> Unit) = runBlocking {
    val context = instrumentation.targetContext
    val prepare = GlobalContext.get().get<PrepareApkAnalysisPackageUseCase>()
    val source = prepare(context.cacheDir, Uri.fromFile(file)) as PrepareApkAnalysisPackageUseCase.Result.Available
    try {
      val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", source.file)
      val intent = Intent(Intent.ACTION_VIEW, uri, context, ApkDetailActivity::class.java)
        .setDataAndType(uri, "application/vnd.android.package-archive")
      ActivityScenario.launch<ApkDetailActivity>(intent).use(checkArchive)
    } finally {
      source.file.deleteApkAnalysisCache()
    }
  }

  private fun BaseAppDetailActivity.hasToolbarAction(action: AppDetailToolbarAction): Boolean {
    val adapter = findViewById<RecyclerView>(R.id.rv_toolbar).adapter as? AppDetailToolbarAdapter
    return adapter?.data?.any { it.action == action } == true
  }

  private fun visibleBounds(view: View): Rect = Rect().also { assertTrue(view.getGlobalVisibleRect(it)) }

  private fun assertReversibleCollapse(labels: BundleUpLabelsView) {
    val owner = labels.findViewById<TextView>(R.id.bundle_up_label)
    val split = labels.findViewById<TextView>(R.id.bundle_up_split_label)
    val startY = owner.translationY
    val startAlpha = split.alpha
    val button = labels.parent as View
    assertEquals(null, ViewCompat.getStateDescription(button))
    labels.setCollapseFraction(0.5f)
    val middleY = owner.translationY
    val middleAlpha = split.alpha
    labels.setCollapseFraction(1f)
    assertEquals(split.text.toString(), ViewCompat.getStateDescription(button)?.toString())
    assertTrue(startY > middleY && middleY > owner.translationY)
    assertTrue(startAlpha < middleAlpha && middleAlpha < split.alpha)
    assertTrue("Parent label should ease upward", abs(middleY - (startY + owner.translationY) / 2f) > 0.1f)
    assertTrue("Filename should fade nonlinearly", abs(middleAlpha - (startAlpha + split.alpha) / 2f) > 0.01f)
    labels.setCollapseFraction(0.5f)
    assertEquals(middleY, owner.translationY, 0.01f)
    assertEquals(middleAlpha, split.alpha, 0.001f)
    labels.setCollapseFraction(0f)
    assertEquals(null, ViewCompat.getStateDescription(button))
    assertEquals(startY, owner.translationY, 0.01f)
    assertEquals(startAlpha, split.alpha, 0.001f)
  }

  private fun View.isVisiblyDrawn() = isShown && alpha > 0.01f

  private fun awaitUi(message: String, condition: () -> Boolean) = awaitUiState(message, 30_000, condition)

  private fun tapLabel(root: ViewGroup, label: TextView) {
    val bounds = Rect().also(label::getDrawingRect)
    root.offsetDescendantRectToMyCoords(label, bounds)
    val time = SystemClock.uptimeMillis()
    for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
      val event = MotionEvent.obtain(time, time, action, bounds.exactCenterX(), bounds.exactCenterY(), 0)
      try {
        root.dispatchTouchEvent(event)
      } finally {
        event.recycle()
      }
    }
  }

  @Test
  @SdkSuppress(minSdkVersion = 34)
  fun iconResultsAvoidUriPermissionChecksAndRemainDistinct() {
    val uri = Uri.parse("content://${instrumentation.targetContext.packageName}.fileprovider/icons/a%20b.png")
    val result = iconShareResult(uri)
    assertNull(result.data)
    assertNull(result.clipData)
    assertEquals(uri.toString(), result.getStringExtra(EXTRA_ICON_URI))
    assertFalse(result.filterEquals(iconShareResult(uri.buildUpon().appendPath("other.png").build())))
  }

  @Test
  fun iconShareRejectsStaleCallbacksAndRepeatedLayerClicks() {
    val shared = mutableListOf<Uri>()
    val monitor = object : Instrumentation.ActivityMonitor() {
      override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
        if (intent.action != Intent.ACTION_CHOOSER) return null
        shared += requireNotNull(intent.clipData?.getItemAt(0)?.uri)
        return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
      }
    }
    instrumentation.addMonitor(monitor)
    try {
      ActivityScenario.launch<AppDetailActivity>(detailIntent(second)).use { scenario ->
        awaitPackage(scenario, second)
        val icon = ColorDrawable(Color.BLUE)
        lateinit var oldClick: (Drawable, String?) -> Unit
        scenario.onActivity { host ->
          oldClick = host.iconShare.bind(IconSource(second, null))
          oldClick(icon, "background")
          host.replaceDetailIntent(detailIntent(first))
        }
        awaitPackage(scenario, first)
        scenario.onActivity { host ->
          oldClick(icon, "foreground")
          val click = host.iconShare.bind(IconSource(first, null))
          click(icon, "foreground")
          click(icon, "background")
        }
        awaitUi("Only the new detail should launch the chooser") { shared.isNotEmpty() }
        scenario.onActivity {
          assertEquals(listOf("${first}_foreground.png"), shared.map { it.lastPathSegment })
        }
      }
    } finally {
      instrumentation.removeMonitor(monitor)
      shared.forEach { instrumentation.targetContext.contentResolver.delete(it, null, null) }
    }
  }

  @Test
  fun ordinaryCollapsedToolbarDrawsTheWholeAppIcon() {
    ActivityScenario.launch<AppDetailActivity>(detailIntent(second)).use { scenario ->
      awaitPackage(scenario, second)
      lateinit var activity: AppDetailActivity
      scenario.onActivity {
        activity = it
        it.findViewById<AppBarLayout>(R.id.header_layout).setExpanded(false, false)
      }
      awaitUi("The ordinary detail title must finish its reveal before sampling its icon") {
        val title = activity.findViewById<View>(R.id.collapsed_toolbar_title)
        title.isShown && title.alpha == 1f && title.translationY == 0f
      }
      val bounds = Rect()
      scenario.onActivity {
        val title = it.findViewById<ViewGroup>(R.id.collapsed_toolbar_title)
        val icon = title.descendants.filterIsInstance<ImageView>().single()
        // A solid foreground makes even transparent launcher-icon margins observable without changing layout.
        icon.foreground = ColorDrawable(Color.MAGENTA)
        val location = IntArray(2).also(icon::getLocationInWindow)
        bounds.set(location[0], location[1], location[0] + icon.width, location[1] + icon.height)
      }
      val pixels = Bitmap.createBitmap(bounds.width(), bounds.height(), Bitmap.Config.ARGB_8888)
      fun isMarker(x: Int, y: Int): Boolean {
        val color = pixels.getPixel(x, y)
        return Color.red(color) >= 250 && Color.green(color) <= 5 && Color.blue(color) >= 250
      }
      try {
        val handler = Handler(Looper.getMainLooper())
        val deadline = SystemClock.uptimeMillis() + 5_000
        do {
          val copied = CountDownLatch(1)
          var result = PixelCopy.ERROR_UNKNOWN
          PixelCopy.request(activity.window, Rect(bounds), pixels, {
            result = it
            copied.countDown()
          }, handler)
          assertTrue("Window copy timed out", copied.await(5, TimeUnit.SECONDS))
          assertEquals(PixelCopy.SUCCESS, result)
        } while (!isMarker(pixels.width / 2, pixels.height / 2) && SystemClock.uptimeMillis() < deadline)
        assertTrue("The window must contain the fully revealed icon", isMarker(pixels.width / 2, pixels.height / 2))
        val columns = (1 until pixels.width - 1).filter { x ->
          (1 until pixels.height - 1).all { y -> isMarker(x, y) }
        }
        assertEquals(
          "Fully drawn icon columns ${columns.firstOrNull()}..${columns.lastOrNull()} of ${pixels.width}px at $bounds",
          pixels.width - 2,
          columns.size
        )
      } finally {
        pixels.recycle()
      }
    }
  }

  @Test
  fun bundleSheetRejectsOldRowsWhenTargetChanges() {
    ActivityScenario.launch<AppDetailActivity>(detailIntent(first)).use { scenario ->
      awaitPackage(scenario, first)
      val tag = AppBundleBottomSheetDialogFragment::class.java.name
      lateinit var activity: AppDetailActivity
      lateinit var sheet: AppBundleBottomSheetDialogFragment
      scenario.onActivity {
        activity = it
        val model = ViewModelProvider(it)[DetailViewModel::class.java]
        // Use two installed, readable files so the test also works on devices without Play splits.
        val selected = it.packageManager.getPackageInfo(first, 0)
        selected.applicationInfo = ApplicationInfo(checkNotNull(selected.applicationInfo)).apply {
          splitSourceDirs = arrayOf(instrumentation.context.applicationInfo.sourceDir)
        }
        model.initPackageInfo(selected)
        FeaturesDialog.showSplitApksDialog(it, model.loadedPackageSource)
        sheet = it.supportFragmentManager.findFragmentByTag(tag) as AppBundleBottomSheetDialogFragment
      }
      awaitUi("Bundle must contain a clickable APK row") {
        sheet.root.descendants.filterIsInstance<AppBundleItemView>().any { it.isShown && it.isClickable }
      }
      scenario.onActivity {
        val oldRow = sheet.root.descendants.filterIsInstance<AppBundleItemView>().first { row -> row.isClickable }
        val method = android.app.Activity::class.java.getDeclaredMethod("onNewIntent", Intent::class.java)
        method.isAccessible = true
        method.invoke(it, detailIntent(second))
        val model = ViewModelProvider(it)[DetailViewModel::class.java]
        val newSource = model.requestedPackageSource
        oldRow.performClick()
        assertEquals("The previous APK must stop accepting clicks as soon as the intent changes", newSource, model.requestedPackageSource)
        assertFalse(it.findViewById<View>(R.id.bundle_up_button)?.isShown == true)
      }
      awaitPackage(scenario, second)
      awaitUi("An open bundle must close when the host switches to a single APK") {
        activity.supportFragmentManager.findFragmentByTag(tag) == null
      }
      scenario.onActivity {
        FeaturesDialog.showSplitApksDialog(it, ViewModelProvider(it)[DetailViewModel::class.java].loadedPackageSource)
      }
      awaitUi("A single APK cannot become a one-item bundle") { activity.supportFragmentManager.findFragmentByTag(tag) == null }
    }
  }

  @Test
  fun appInformationNavigatesInPlaceRestoresLanguageCoverageAndClosesOnSourceSwitch() {
    val maps = "com.google.android.apps.maps"
    val target = if (instrumentation.targetContext.packageManager.getInstalledApplications(0).any { it.packageName == maps }) maps else second
    ActivityScenario.launch<AppDetailActivity>(detailIntent(target)).use { scenario ->
      lateinit var host: AppDetailActivity
      scenario.onActivity { host = it }
      awaitPackage(scenario, target)
      val sheet = openAppInformation(host)
      lateinit var link: TextView
      awaitUi("The properties list must show attributes and its documentation link") {
        val root = sheet.requireView() as ViewGroup
        val views = root.descendants
        link = views.filterIsInstance<TextView>().firstOrNull { it.isShown && it.contentDescription == host.getString(R.string.lib_detail_app_props_tip) } ?: return@awaitUi false
        link.layout != null && views.filterIsInstance<AppPropItemView>().any { it.isShown }
      }
      scenario.onActivity { assertTextCentered(link, sheet.requireView() as ViewGroup) }
      val menu = openSectionMenu(sheet)
      awaitUi("The popup must receive keyboard focus before pressing Back") { menu.hasWindowFocus() }
      instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
      awaitUi("Back from the popup must keep the current page and sheet open") {
        !menu.isShown && appInformation(host) === sheet && showsSection(sheet, R.string.lib_detail_app_props_title)
      }
      clickInformationSection(sheet, R.string.language_resources)
      awaitUi("A real installed package must show measured coverage") { hasLocalizedCoverage(sheet) }
      scenario.onActivity { assertOnlyDialog(host, sheet) }
      scenario.recreate()
      scenario.onActivity { host = it }
      lateinit var restored: AppInformationDialogFragment
      awaitUi("Recreation must restore the selected title and its coverage") {
        restored = appInformation(host) ?: return@awaitUi false
        showsSection(restored, R.string.language_resources) && hasLocalizedCoverage(restored)
      }
      clickInformationSection(restored, R.string.lib_detail_app_props_title)
      clickInformationSection(restored, R.string.language_resources)
      awaitUi("Returning to languages must reopen coverage in the same dialog") { hasLocalizedCoverage(restored) }
      scenario.onActivity { assertOnlyDialog(it, restored) }
      val next = if (target == second) first else second
      scenario.onActivity { it.startActivity(detailIntent(next)) }
      awaitPackage(scenario, next)
      awaitUi("Old coverage must close when opening another app") { appInformation(host) == null }
    }
  }

  @Test
  fun bundledFontDetectionUpdatesTheAlreadyOpenSectionMenu() {
    ActivityScenario.launch<AppDetailActivity>(detailIntent(second)).use { scenario ->
      lateinit var host: AppDetailActivity
      scenario.onActivity { host = it }
      awaitPackage(scenario, second)
      val sheet = openAppInformation(host)
      lateinit var model: DetailViewModel
      scenario.onActivity {
        model = ViewModelProvider(it)[DetailViewModel::class.java]
        model.featureState.setBundledFonts(model.packageInfo, emptyList())
      }
      openSectionMenu(sheet, fontsAvailable = false)
      scenario.onActivity {
        val entry = BundledFontEntry(checkNotNull(model.packageInfo.applicationInfo).sourceDir, "assets/menu-test.ttf", 0)
        model.featureState.setBundledFonts(model.packageInfo, listOf(entry))
      }
      awaitSectionMenu(sheet, fontsAvailable = true)
      scenario.onActivity { model.featureState.setBundledFonts(model.packageInfo, emptyList()) }
      awaitSectionMenu(sheet, fontsAvailable = false)
    }
  }

  @Test
  fun sharedStandaloneApkShowsItsLanguageResources() {
    val context = instrumentation.targetContext
    val intent = Intent(context, ApkDetailActivity::class.java)
      .setAction(Intent.ACTION_SEND)
      .setType("application/vnd.android.package-archive")
      .putExtra(Intent.EXTRA_STREAM, Uri.fromFile(File(context.applicationInfo.sourceDir)))
    ActivityScenario.launch<ApkDetailActivity>(intent).use { scenario ->
      lateinit var host: ApkDetailActivity
      scenario.onActivity { host = it }
      val sheet = openAppInformation(host)
      clickInformationSection(sheet, R.string.language_resources, fontsAvailable = false)
      awaitUi("The standalone archive must show its default language and measured localized coverage") {
        val defaultLabel = sheet.getString(R.string.language_default_strings)
        val label = (sheet.requireView() as ViewGroup).descendants.filterIsInstance<TextView>()
          .firstOrNull { it.id == R.id.language_name && it.text == defaultLabel && it.isShown } ?: return@awaitUi false
        val tag = (label.parent as ViewGroup).findViewById<TextView>(R.id.language_tag)
        tag.isShown && tag.text == "en-US" && hasLocalizedCoverage(sheet)
      }
      instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
      awaitUi("Back from a section must close the sheet and keep the archive open") {
        appInformation(host) == null && !host.isFinishing
      }
    }
  }

  @Test
  fun appInformationXmlBackReturnsToProperties() {
    ActivityScenario.launch<AppDetailActivity>(detailIntent(second)).use { scenario ->
      lateinit var host: AppDetailActivity
      scenario.onActivity { host = it }
      awaitPackage(scenario, second)
      val sheet = openAppInformation(host)
      val behavior = (sheet.requireDialog() as BottomSheetDialog).behavior
      scenario.onActivity { behavior.state = BottomSheetBehavior.STATE_EXPANDED }
      awaitUi("Expand the sheet before scrolling to the XML property") {
        behavior.state == BottomSheetBehavior.STATE_EXPANDED
      }
      fun propertyRow(key: String, scrollIntoView: Boolean = false): AppPropItemView? {
        val visible = (sheet.view as ViewGroup).descendants.filterIsInstance<AppPropItemView>().firstOrNull { it.isShown } ?: return null
        val list = visible.parent as RecyclerView
        val holder = list.getChildViewHolder(visible)
        val rows = holder.bindingAdapter as? AppPropsAdapter ?: return null
        val index = rows.data.indexOfFirst { it.key == key }
        if (index < 0) return null
        val position = index + holder.absoluteAdapterPosition - holder.bindingAdapterPosition
        val row = list.findViewHolderForAdapterPosition(position)?.itemView as? AppPropItemView
        if (row?.getGlobalVisibleRect(Rect()) == true) return row
        if (scrollIntoView) (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(position, 0)
        return null
      }
      fun AppPropItemView.clickPreview() = descendants.filterIsInstance<ImageButton>().single { it.isShown && it.isClickable }.performClick()
      fun hasExpandedLabel() = propertyRow("label", scrollIntoView = true)?.descendants?.filterIsInstance<TextView>()
        ?.any { it.text == host.getString(R.string.app_name) } == true
      awaitUi("The app label must have a preview") { propertyRow("label", scrollIntoView = true)?.clickPreview() == true }
      awaitUi("The resolved app label must be displayed") { hasExpandedLabel() }
      fun RecyclerView.distanceFromEnd(): Int? {
        val last = findViewHolderForAdapterPosition(requireNotNull(adapter).itemCount - 1)?.itemView
        return last?.let { it.bottom - (height - paddingBottom) }
      }
      scenario.onActivity {
        val list = requireNotNull(propertyRow("label")).parent as RecyclerView
        list.scrollToPosition(requireNotNull(list.adapter).itemCount - 1)
      }
      var xmlRowTop = 0
      var propertiesListHeight = 0
      awaitUi("The network security row must be visible with the scrolled list at its end") {
        val row = propertyRow("networkSecurityConfig") ?: return@awaitUi false
        val list = row.parent as RecyclerView
        if (!list.canScrollVertically(-1) || list.distanceFromEnd() != 0) return@awaitUi false
        xmlRowTop = row.top
        propertiesListHeight = list.height
        true
      }
      fun openXmlPreview() = awaitUi("The app's network security configuration must be available for preview") {
        propertyRow("networkSecurityConfig")?.clickPreview() == true
      }
      fun assertReadingStateRestored(distanceFromEnd: Int = 0) {
        awaitUi("Returning from XML must restore the network security row and the original distance from the end ($distanceFromEnd px)") {
          val row = propertyRow("networkSecurityConfig") ?: return@awaitUi false
          val list = row.parent as RecyclerView
          appInformation(host) === sheet && showsSection(sheet, R.string.lib_detail_app_props_title) &&
            list.height == propertiesListHeight && list.distanceFromEnd() == distanceFromEnd && row.top == xmlRowTop
        }
      }
      fun awaitXmlPreview() = awaitUi("The XML must be visible below the selector once the panel fits its content") {
        val selector = sectionSelector(sheet) ?: return@awaitUi false
        val root = sheet.requireView() as ViewGroup
        val xml = root.descendants.filterIsInstance<TextView>().firstOrNull { it.isShown && it.text.contains("network-security-config") }
        val textBounds = Rect()
        root.getChildAt(root.childCount - 1).bottom == root.height - root.paddingBottom &&
          xml?.getGlobalVisibleRect(textBounds) == true && visibleBounds(selector).bottom <= textBounds.top
      }
      openXmlPreview()
      awaitXmlPreview()
      scenario.onActivity { assertOnlyDialog(host, sheet) }
      instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
      assertReadingStateRestored()
      openXmlPreview()
      awaitXmlPreview()
      clickInformationSection(sheet, R.string.lib_detail_app_props_title)
      assertReadingStateRestored()
      val nearEnd = 12.dp
      scenario.onActivity {
        val row = requireNotNull(propertyRow("networkSecurityConfig"))
        val list = row.parent as RecyclerView
        list.scrollBy(0, -nearEnd)
        assertEquals(nearEnd, list.distanceFromEnd())
        xmlRowTop = row.top
      }
      openXmlPreview()
      awaitXmlPreview()
      instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
      assertReadingStateRestored(nearEnd)
      awaitUi("The label preview must remain expanded after returning from XML") { hasExpandedLabel() }
    }
  }

  private fun appInformation(host: BaseAppDetailActivity) = host.supportFragmentManager.findFragmentByTag(AppInformationDialogFragment::class.java.name) as? AppInformationDialogFragment

  private fun sectionSelector(sheet: AppInformationDialogFragment) = sheet.view?.findViewById<TextView>(R.id.app_information_section)

  private fun hasLocalizedCoverage(sheet: AppInformationDialogFragment): Boolean {
    val root = sheet.view as? ViewGroup ?: return false
    return root.descendants.any { track ->
      if (track.id != R.id.track || !track.isShown) return@any false
      val row = track.parent as ViewGroup
      row.findViewById<View>(R.id.language_tag).isShown && row.findViewById<TextView>(R.id.language_name).text != sheet.getString(R.string.language_default_strings)
    }
  }

  private fun showsSection(sheet: AppInformationDialogFragment, title: Int): Boolean {
    val selector = sectionSelector(sheet) ?: return false
    return selector.isShown && selector.isLaidOut && !selector.isLayoutRequested && selector.layout != null && selector.text.toString() == sheet.getString(title)
  }

  private fun assertSectionAppearance(sheet: AppInformationDialogFragment, title: Int) = instrumentation.runOnMainSync {
    val selector = requireNotNull(sectionSelector(sheet))
    assertEquals(sheet.getString(title), selector.text.toString())
    assertTrue("Section title must open its menu", selector.isClickable)
    val (icon, _, arrow) = selector.compoundDrawablesRelative
    requireNotNull(icon) { "Missing category icon for ${selector.text}" }
    requireNotNull(arrow) { "Missing dropdown arrow for ${selector.text}" }
    assertTrue("Empty category icon bounds for ${selector.text}: ${icon.bounds}", !icon.bounds.isEmpty)
    assertEquals("Category icon and arrow widths for ${selector.text}", arrow.bounds.width(), icon.bounds.width())
    assertEquals("Category icon and arrow heights for ${selector.text}", arrow.bounds.height(), icon.bounds.height())
    assertTextCentered(selector, sheet.requireView() as ViewGroup)
    val iconRes = when (title) {
      R.string.lib_detail_app_props_title -> R.drawable.ic_app_prop
      R.string.language_resources -> R.drawable.ic_language
      R.string.string_bundled_fonts -> R.drawable.ic_feature_bundled_fonts
      else -> error("Unknown section: ${selector.text}")
    }
    val actual = icon.toBitmap(icon.bounds.width(), icon.bounds.height())
    val expected = requireNotNull(AppCompatResources.getDrawable(selector.context, iconRes)).toBitmap(actual.width, actual.height)
    var overlap = 0
    var union = 0
    for (y in 0 until actual.height) {
      for (x in 0 until actual.width) {
        val actualInk = Color.alpha(actual.getPixel(x, y)) >= 128
        val expectedInk = Color.alpha(expected.getPixel(x, y)) >= 128
        if (actualInk && expectedInk) overlap++
        if (actualInk || expectedInk) union++
      }
    }
    // Hardware and software vector rendering can differ at antialiased edges.
    assertTrue("Icon for ${selector.text}: $overlap / $union pixels overlap", union > 0 && overlap >= union * 0.9f)
  }

  private fun assertTextCentered(label: TextView, sheet: ViewGroup) {
    val layout = requireNotNull(label.layout)
    val bounds = Rect().also(label::getDrawingRect)
    sheet.offsetDescendantRectToMyCoords(label, bounds)
    val textOrigin = bounds.left + label.totalPaddingLeft
    for (line in 0 until layout.lineCount) {
      val lineCenter = textOrigin + (layout.getLineLeft(line) + layout.getLineRight(line)) / 2f
      assertEquals("Center of '${label.text}' line $line: bounds=$bounds, left padding=${label.totalPaddingLeft}, layoutWidth=${layout.width}", sheet.width / 2f, lineCenter, 1f)
    }
  }

  private fun openSectionMenu(sheet: AppInformationDialogFragment, fontsAvailable: Boolean? = null): ListView {
    awaitUi("The section title must open its popup") {
      sectionSelector(sheet)?.let { it.isShown && it.isEnabled && it.performClick() } == true
    }
    return awaitSectionMenu(sheet, fontsAvailable)
  }

  private fun awaitSectionMenu(sheet: AppInformationDialogFragment, fontsAvailable: Boolean?): ListView {
    val basicTitles = listOf(R.string.lib_detail_app_props_title, R.string.language_resources).map(sheet::getString)
    val allTitles = basicTitles + sheet.getString(R.string.string_bundled_fonts)
    val expectedTitles = when (fontsAvailable) {
      true -> listOf(allTitles)
      false -> listOf(basicTitles)
      null -> listOf(basicTitles, allTitles)
    }
    lateinit var menu: ListView
    awaitUi("The popup must show the available sections in order (fonts=$fontsAvailable)") {
      menu = WindowInspectorCompat.getGlobalWindowViews().asSequence().filterIsInstance<ViewGroup>()
        .flatMap { it.descendants.filterIsInstance<ListView>() }
        .firstOrNull { list ->
          val labels = list.children.filterIsInstance<TextView>().map { it.text.toString() }.toList()
          list.isShown && list.childCount == labels.size && labels in expectedTitles
        } ?: return@awaitUi false
      true
    }
    instrumentation.runOnMainSync {
      val selected = requireNotNull(sectionSelector(sheet)).text.toString()
      menu.children.forEach { row ->
        val title = (row as TextView).text.toString()
        val node = row.createAccessibilityNodeInfo()
        assertTrue("Section $title must expose a checkable action", node.isCheckable)
        assertEquals("Checked state of $title", selected == title, node.isChecked)
      }
    }
    return menu
  }

  private fun clickInformationSection(sheet: AppInformationDialogFragment, title: Int, fontsAvailable: Boolean? = null) {
    val menu = openSectionMenu(sheet, fontsAvailable)
    instrumentation.runOnMainSync {
      val label = menu.descendants.filterIsInstance<TextView>().single { it.text == sheet.getString(title) }
      val index = menu.getPositionForView(label)
      assertTrue(menu.performItemClick(menu.getChildAt(index - menu.firstVisiblePosition), index, menu.getItemIdAtPosition(index)))
    }
    awaitUi("Selecting a section must close the popup and update the title") { !menu.isShown && showsSection(sheet, title) }
    assertSectionAppearance(sheet, title)
  }

  private fun assertOnlyDialog(host: BaseAppDetailActivity, sheet: AppInformationDialogFragment) {
    assertEquals(listOf(sheet), host.supportFragmentManager.fragments.filterIsInstance<DialogFragment>().filter { it.dialog?.isShowing == true })
    assertTrue(sheet.childFragmentManager.fragments.filterIsInstance<DialogFragment>().none { it.dialog?.isShowing == true })
  }

  private fun openAppInformation(host: BaseAppDetailActivity): AppInformationDialogFragment {
    val title = host.getString(R.string.app_information)
    awaitUi("App information must be the only entry for properties, languages and fonts") {
      val buttons = (host.window.decorView as ViewGroup).descendants.filterIsInstance<FeatureLabelView>()
      val firstButton = buttons.firstOrNull() ?: return@awaitUi false
      val rail = firstButton.parent as RecyclerView
      val adapter = rail.getChildViewHolder(firstButton).bindingAdapter as? FeatureAdapter ?: return@awaitUi false
      if (ViewModelProvider(host)[DetailViewModel::class.java].featureState.isLoading.value) return@awaitUi false
      val titles = adapter.data.map { it.titleRes }
      assertFalse(titles.any { it == R.string.lib_detail_app_props_title || it == R.string.language_resources || it == R.string.string_bundled_fonts })
      val button = buttons.firstOrNull { it.contentDescription == title && it.isShown }
      if (button != null) {
        assertEquals(1, titles.count { it == R.string.app_information })
        return@awaitUi button.performClick()
      }
      val position = titles.indexOf(R.string.app_information)
      if (position >= 0) rail.scrollToPosition(position)
      false
    }
    lateinit var sheet: AppInformationDialogFragment
    awaitUi("The sheet must show its bound properties title") {
      sheet = appInformation(host) ?: return@awaitUi false
      showsSection(sheet, R.string.lib_detail_app_props_title)
    }
    assertSectionAppearance(sheet, R.string.lib_detail_app_props_title)
    return sheet
  }

  @Test
  fun bundledFontsSheetRestoresItsPreviewAndClosesOnPackageSwitch() {
    val maps = "com.google.android.apps.maps"
    val fontPath = "assets/ProductSans-Regular.ttf"
    val source = instrumentation.targetContext.packageManager.getInstalledApplications(0).firstOrNull { it.packageName == maps }?.sourceDir
    assumeTrue("Requires Maps with its Product Sans font", source != null && ZipFile(source).use { it.getEntry(fontPath) != null })
    ActivityScenario.launch<AppDetailActivity>(detailIntent(maps)).use { scenario ->
      lateinit var host: AppDetailActivity
      fun hasPreview(): Boolean {
        val root = appInformation(host)?.view as? ViewGroup ?: return false
        val path = root.descendants.filterIsInstance<TextView>().firstOrNull { it.isShown && it.text.toString() == fontPath } ?: return false
        val row = (path.parent as ViewGroup).children.filterIsInstance<TextView>().map { it.text.toString() }.toList()
        val weight = java.text.NumberFormat.getIntegerInstance(host.resources.configuration.locales[0]).format(400)
        return "Product Sans" in row && "Aa 0123" in row && row.any { it.contains(host.getString(R.string.bundled_font_weight, weight)) }
      }
      scenario.onActivity { host = it }
      awaitPackage(scenario, maps)
      val sheet = openAppInformation(host)
      clickInformationSection(sheet, R.string.string_bundled_fonts, fontsAvailable = true)
      awaitUi("A bundled face must render its Latin sample") { hasPreview() }
      scenario.onActivity { assertOnlyDialog(host, sheet) }
      scenario.recreate()
      scenario.onActivity { host = it }
      awaitUi("The restored sheet must render the font sample after the scan") {
        hasPreview() && !ViewModelProvider(host)[DetailViewModel::class.java].featureState.isLoading.value
      }
      scenario.onActivity {
        val model = ViewModelProvider(it)[DetailViewModel::class.java]
        model.featureState.setBundledFonts(model.packageInfo, emptyList())
      }
      awaitUi("A font page with no detected faces must return to properties") {
        appInformation(host)?.let { showsSection(it, R.string.lib_detail_app_props_title) } == true
      }
      scenario.onActivity { it.startActivity(detailIntent(second)) }
      awaitPackage(scenario, second)
      awaitUi("The previous font sheet must close when opening LibChecker") { appInformation(host) == null }
    }
  }

  @Test
  fun restoredXposedSheetRejectsPreviewPlaceholder() {
    ActivityScenario.launch<AppDetailActivity>(detailIntent(first)).use { scenario ->
      awaitPackage(scenario, first)
      val tag = XposedInfoDialogFragment::class.java.name
      scenario.onActivity {
        XposedInfoDialogFragment().showForSource(it, ViewModelProvider(it)[DetailViewModel::class.java].loadedPackageSource)
      }
      scenario.recreate()
      lateinit var activity: AppDetailActivity
      scenario.onActivity { activity = it }
      awaitUi("The same source must retain its open sheet through recreation") {
        activity.supportFragmentManager.findFragmentByTag(tag)?.view?.isShown == true
      }
      lateinit var arguments: Bundle
      lateinit var saved: Fragment.SavedState
      lateinit var model: DetailViewModel
      scenario.onActivity {
        val manager = it.supportFragmentManager
        val sheet = checkNotNull(manager.findFragmentByTag(tag))
        arguments = Bundle(sheet.requireArguments())
        saved = checkNotNull(manager.saveFragmentInstanceState(sheet))
        model = ViewModelProvider(it)[DetailViewModel::class.java]
        // Drive the same state that a completed URL preview publishes, independently of network access.
        model.loadApkPreview("invalid URL")
        model.initPackageInfo(PackageInfo())
      }
      awaitUi("Changing to a URL preview must close the old Xposed sheet") { activity.supportFragmentManager.findFragmentByTag(tag) == null }
      scenario.onActivity {
        XposedInfoDialogFragment().also { restored ->
          restored.arguments = arguments
          restored.setInitialSavedState(saved)
          restored.showNow(it.supportFragmentManager, tag)
        }
      }
      awaitUi("A restored sheet must reject the URL preview's empty PackageInfo") { activity.supportFragmentManager.findFragmentByTag(tag) == null }
      assertNull(runBlocking { model.getXposedInfoBottomSheetDisplay(PackageInfo()) })
    }
  }

  @Test
  fun legacyNewIntentMustSwitchPackage() {
    ActivityScenario.launch<AppDetailActivity>(detailIntent(first)).use { scenario ->
      scenario.onActivity { activity ->
        assertEquals(first, activity.requirePackageName())
        // Instrumentation forwards to the new overload on API 35+, so invoke the legacy entry directly.
        android.app.Activity::class.java.getDeclaredMethod("onNewIntent", Intent::class.java).apply { isAccessible = true }.invoke(activity, detailIntent(second))
        assertEquals("Legacy intent delivery must switch to the requested app", second, activity.requirePackageName())
        assertEquals(second, activity.intent.getStringExtra(EXTRA_PACKAGE_NAME))
      }
      awaitPackage(scenario, second)
    }
  }

  @Test
  fun reusedActivityMustRetainNewPackageAfterRecreation() {
    ActivityScenario.launch<AppDetailActivity>(detailIntent(first)).use { scenario ->
      var oldActivity: AppDetailActivity? = null
      scenario.onActivity { activity ->
        oldActivity = activity
        activity.startActivity(detailIntent(second))
      }
      scenario.awaitActivity("Real launch must deliver the second intent before recreation") { it.requirePackageName() == second }
      scenario.onActivity { activity ->
        assertSame("singleTask should reuse the existing activity", oldActivity, activity)
      }
      awaitPackage(scenario, second)
      scenario.recreate()
      scenario.onActivity { activity ->
        assertEquals("Recreation must retain the latest requested app", second, activity.requirePackageName())
        assertEquals(second, activity.intent.getStringExtra(EXTRA_PACKAGE_NAME))
      }
      awaitPackage(scenario, second)
    }
  }

  private fun awaitPackage(scenario: ActivityScenario<AppDetailActivity>, expected: String): AppDetailActivity {
    lateinit var host: AppDetailActivity
    val monitor = ActivityLifecycleMonitorRegistry.getInstance()
    awaitUi("The displayed package must finish loading: $expected") {
      // During recreation the scenario briefly has no activity. Check and read
      // in the same main-thread callback so destruction cannot interleave.
      if (monitor.getActivitiesInStage(Stage.RESUMED).none { it is AppDetailActivity }) return@awaitUi false
      scenario.onActivity { host = it }
      if (host.lifecycle.currentState != Lifecycle.State.RESUMED) return@awaitUi false
      val model = ViewModelProvider(host)[DetailViewModel::class.java]
      model.isPackageInfoAvailable() && model.packageName() == expected && model.rendered
    }
    return host
  }
}
