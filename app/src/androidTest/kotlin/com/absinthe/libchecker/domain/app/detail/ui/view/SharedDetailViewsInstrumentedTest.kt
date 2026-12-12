package com.absinthe.libchecker.domain.app.detail.ui.view

import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.graphics.drawable.toBitmap
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.app.detail.action.AppInstalledTimeDisplayData
import com.absinthe.libchecker.domain.app.detail.model.AppBundleDisplayData
import com.absinthe.libchecker.domain.app.detail.model.AppBundleItem
import com.absinthe.libchecker.domain.app.detail.model.AppInstallSourceBottomSheetDisplay
import com.absinthe.libchecker.domain.app.detail.model.AppInstallSourceItemContent
import com.absinthe.libchecker.domain.app.detail.model.AppInstallSourceItemDisplay
import com.absinthe.libchecker.domain.app.detail.ui.DetailFeatureListController
import com.absinthe.libchecker.domain.snapshot.detail.model.SnapshotTitleDisplayData
import com.absinthe.libchecker.domain.snapshot.detail.model.SnapshotTitlePackageSizeData
import com.absinthe.libchecker.domain.snapshot.detail.ui.model.SnapshotNoDiffMode
import com.absinthe.libchecker.domain.snapshot.detail.ui.model.SnapshotNoDiffRenderState
import com.absinthe.libchecker.domain.snapshot.detail.ui.view.SnapshotEmptyView
import com.absinthe.libchecker.domain.snapshot.detail.ui.view.SnapshotNoDiffBSView
import com.absinthe.libchecker.domain.snapshot.detail.ui.view.SnapshotPackageChangeView
import com.absinthe.libchecker.domain.snapshot.detail.ui.view.SnapshotTitleView
import com.absinthe.libchecker.ui.app.BottomSheetRecyclerView
import com.absinthe.libchecker.utils.dex.DexOptimizationReader.DexFileOptimizationInfo
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.view.app.AppIconPlaceholder
import com.absinthe.libchecker.view.app.AppItemView
import com.absinthe.libchecker.view.app.BottomSheetScaffoldView
import com.google.android.material.R as MaterialR
import com.google.android.material.card.MaterialCardView
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SharedDetailViewsInstrumentedTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()

  @Test
  fun rebindingFeaturesDoesNotLeaveDiscardedListsSubscribed() = instrumentation.runOnMainSync {
    val context = ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme)
    val header = FrameLayout(context).apply {
      layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    val features = DetailFeatureListController(header) {}
    features.attachWithAnimation()
    repeat(3) {
      val previous = header.children.filterIsInstance<RecyclerView>().single()
      features.reset()
      features.attachWithAnimation()
      val current = header.children.filterIsInstance<RecyclerView>().single()
      assertTrue("Discarded feature lists must unsubscribe from the shared adapter", previous === current || previous.adapter == null)
    }
  }

  @Test
  fun bundleTitleAndChartAreCenteredAcrossTheFullSheet() = instrumentation.runOnMainSync {
    val context = ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme)
    var opened: AppBundleItem? = null
    val sheet = AppBundleBottomSheetView(context) { opened = it }
    val item = AppBundleItem("base.apk", "Base APK", "125 MB", 1.0, "100.0%", "base.apk, 125 MB", File(context.applicationInfo.sourceDir))
    sheet.bind(AppBundleDisplayData(listOf(item), "125 MB"))
    sheet.measureAndLayout(360.dp)
    val title = sheet.getHeaderView().title
    val sharedTitle = BottomSheetScaffoldView(context).getHeaderView().title
    assertEquals(sharedTitle.textSize, title.textSize, 0f)
    assertEquals(sharedTitle.typeface, title.typeface)
    assertEquals(sharedTitle.paint.isFakeBoldText, title.paint.isFakeBoldText)
    val titleBounds = Rect(0, 0, title.width, title.height)
    sheet.offsetDescendantRectToMyCoords(title, titleBounds)
    val titleLayout = title.layout
    val titleCenterX = titleBounds.left + title.totalPaddingLeft + (titleLayout.getLineLeft(0) + titleLayout.getLineRight(0)) / 2f
    assertEquals(sheet.width / 2f, titleCenterX, 1f)
    val chart = sheet.descendants.filterIsInstance<AppBundleSizeChart>().single()
    val bounds = Rect(0, 0, chart.width, chart.height)
    sheet.offsetDescendantRectToMyCoords(chart, bounds)
    assertTrue(bounds.width() > 0)
    assertEquals(sheet.width / 2f, bounds.exactCenterX(), 1f)
    assertTrue(sheet.descendants.filterIsInstance<AppBundleItemView>().single().performClick())
    assertEquals(item, opened)
  }

  @Test
  fun bundleSizesUseTheSheetDisplayDensity() = instrumentation.runOnMainSync {
    val base = instrumentation.targetContext
    val config = Configuration(base.resources.configuration).apply {
      densityDpi = if (densityDpi >= 240) 160 else 320
      fontScale = 1f
    }
    val context = ContextThemeWrapper(base.createConfigurationContext(config), R.style.AppTheme)
    val sheet = AppBundleBottomSheetView(context) {}
    val item = AppBundleItem("base.apk", "Base APK", "1 MB", 1.0, "100%", "base.apk")
    sheet.bind(AppBundleDisplayData(listOf(item), "1 MB"))
    val density = context.resources.displayMetrics.density
    sheet.measureAndLayout((360 * density).toInt())
    val chart = sheet.descendants.filterIsInstance<AppBundleSizeChart>().single()
    val row = sheet.descendants.filterIsInstance<AppBundleItemView>().single()
    assertEquals((156 * density).toInt(), chart.height)
    assertEquals((16 * density).toInt(), row.paddingStart)
    assertEquals((16 * density).toInt(), row.paddingEnd)
  }

  @Test
  fun bundleSheetReflowsAtItsMeasuredWidthAndKeepsTheChartStillWhenFilesScroll() {
    val base = instrumentation.targetContext
    instrumentation.runOnMainSync {
      val config = Configuration(base.resources.configuration).apply { fontScale = 1.5f }
      val context = ContextThemeWrapper(base.createConfigurationContext(config), R.style.AppTheme)
      var opened: AppBundleItem? = null
      val sheet = AppBundleBottomSheetView(context) { opened = it }.apply { layoutDirection = View.LAYOUT_DIRECTION_LTR }
      val items = List(20) { index ->
        val name = "split_dynamic_feature_navigation_and_downloads.config.language_$index.apk"
        AppBundleItem(name, "Resources", "12.5 MB", 0.05, "5.0%", "$name, 12.5 MB", File(context.cacheDir, name))
      }
      sheet.bind(AppBundleDisplayData(items, "250 MB"))
      fun layoutAt(width: Int) {
        sheet.measure(
          View.MeasureSpec.makeMeasureSpec(width.dp, View.MeasureSpec.EXACTLY),
          View.MeasureSpec.makeMeasureSpec(480.dp, View.MeasureSpec.AT_MOST)
        )
        sheet.layout(0, 0, sheet.measuredWidth, sheet.measuredHeight)
        val title = sheet.getHeaderView().title
        val lineCenter = (title.layout.getLineLeft(0) + title.layout.getLineRight(0)) / 2f
        assertEquals(sheet.width / 2f, sheet.boundsOf(title).left + title.totalPaddingLeft + lineCenter, 1f)
      }
      fun chartBounds() = sheet.boundsOf(sheet.descendants.filterIsInstance<AppBundleSizeChart>().single())
      fun fileRows() = sheet.descendants.filterIsInstance<AppBundleItemView>()
      fun assertStacked() {
        val chart = chartBounds()
        assertEquals(sheet.width / 2f, chart.exactCenterX(), 1f)
        assertTrue("The file list should follow the chart on a narrow sheet", chart.bottom <= sheet.boundsOf(fileRows().first()).top)
      }

      layoutAt(360)
      assertStacked()
      layoutAt(640)
      val chart = chartBounds()
      val files = sheet.descendants.filterIsInstance<BottomSheetRecyclerView>().single()
      val viewport = sheet.boundsOf(files)
      assertTrue("Chart and files must sit side by side", chart.right <= viewport.left && chart.top < viewport.bottom && viewport.top < chart.bottom)
      val first = fileRows().first()
      val text = first.descendants.filterIsInstance<TextView>().associateBy { it.text.toString() }
      val name = first.boundsOf(text.getValue(items.first().nameText))
      val sizeText = text.getValue(items.first().sizeText)
      val bytes = first.boundsOf(sizeText)
      val rowBounds = Rect(0, 0, first.width, first.height)
      assertTrue(rowBounds.contains(name) && !name.isEmpty && rowBounds.contains(bytes) && !bytes.isEmpty)
      assertEquals("The file size should remain legible at the larger font scale", 0, sizeText.layout.getEllipsisCount(0))
      assertFalse("A long filename must not cover the file size", Rect.intersects(name, bytes))
      assertTrue(files.canScrollVertically(1))
      files.scrollBy(0, 20 * files.height)
      assertTrue(files.canScrollVertically(-1))
      assertEquals("Scrolling the file column must leave the chart in place", chart, chartBounds())
      val selected = items.last()
      assertTrue(fileRows().single { it.contentDescription == selected.contentDescription }.performClick())
      assertEquals(selected, opened)

      files.scrollBy(0, -20 * files.height)
      layoutAt(360)
      assertStacked()
    }
  }

  @Test
  fun rebindingBundleRowUpdatesTheSegmentedCardPosition() = instrumentation.runOnMainSync {
    val context = ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme)
    val row = AppBundleItemView(context) {}
    val card = row.children.filterIsInstance<MaterialCardView>().single()
    val item = AppBundleItem("base.apk", "Base APK", "125 MB", 0.75, "75.0%", "base.apk, 125 MB")
    val states = setOf(android.R.attr.state_first, android.R.attr.state_middle, android.R.attr.state_last, android.R.attr.state_single)
    val positions = listOf(
      Triple(0, 3, android.R.attr.state_first),
      Triple(1, 3, android.R.attr.state_middle),
      Triple(2, 3, android.R.attr.state_last),
      Triple(0, 1, android.R.attr.state_single),
      Triple(0, 3, android.R.attr.state_first)
    )
    for ((index, count, expectedState) in positions) {
      row.bind(AppBundleFileRow(item, Color.RED, index, count))
      assertEquals("Bound position $index/$count", setOf(expectedState), card.drawableState.filter { it in states }.toSet())
    }
  }

  @Test
  fun bundleRowPressReleaseAndRebindKeepShapeAndClickTargetInSync() = instrumentation.runOnMainSync {
    val context = ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme)
    val opened = mutableListOf<AppBundleItem>()
    val row = AppBundleItemView(context) { opened.add(it) }
    val item = AppBundleItem("base.apk", "Base APK", "75 MB", 0.75, "75%", "base.apk, 75 MB", File(context.cacheDir, "base.apk"))
    val split = item.copy(nameText = "split.apk", sourceFile = File(context.cacheDir, "split.apk"))
    row.bind(AppBundleFileRow(item, Color.RED, 1, 3))
    row.measureAndLayout()
    val card = row.children.filterIsInstance<MaterialCardView>().single()
    val bounds = RectF(0f, 0f, card.width.toFloat(), card.height.toFloat())
    val inner = context.resources.getDimension(R.dimen.settings_preference_inner_corner_radius)
    val outer = context.resources.getDimension(R.dimen.settings_preference_corner_radius)
    fun checkCorners(top: Float, bottom: Float) {
      val shape = card.shapeAppearanceModel
      assertEquals(top, shape.topLeftCornerSize.getCornerSize(bounds), 0f)
      assertEquals(top, shape.topRightCornerSize.getCornerSize(bounds), 0f)
      assertEquals(bottom, shape.bottomLeftCornerSize.getCornerSize(bounds), 0f)
      assertEquals(bottom, shape.bottomRightCornerSize.getCornerSize(bounds), 0f)
    }
    val downTime = SystemClock.uptimeMillis()
    fun touchAtLeftEdge(action: Int) {
      val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1f, row.height / 2f, 0)
      try {
        assertTrue(row.dispatchTouchEvent(event))
      } finally {
        event.recycle()
      }
    }
    checkCorners(inner, inner)
    touchAtLeftEdge(MotionEvent.ACTION_DOWN)
    checkCorners(outer, outer)
    touchAtLeftEdge(MotionEvent.ACTION_CANCEL)
    checkCorners(inner, inner)
    assertTrue(row.performClick())

    row.isPressed = true
    row.bind(AppBundleFileRow(split, Color.BLUE, 2, 3))
    assertFalse(row.isPressed)
    checkCorners(inner, outer)
    assertTrue(row.isFocusable)
    assertTrue(row.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
    row.bind(AppBundleFileRow(split.copy(sourceFile = null), Color.BLUE, 0, 1))
    assertFalse(row.isClickable)
    assertFalse(row.isFocusable)
    assertFalse(row.performClick())
    checkCorners(outer, outer)
    assertEquals(listOf(item, split), opened)
  }

  @Test
  fun largeTextBundleRowKeepsValuesReadableOnItsDarkSurface() = instrumentation.runOnMainSync {
    val base = instrumentation.targetContext
    val config = Configuration(base.resources.configuration).apply {
      fontScale = 2f
      uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
    }
    val context = ContextThemeWrapper(base.createConfigurationContext(config), R.style.AppTheme)
    val row = AppBundleItemView(context) {}
    val item = AppBundleItem(
      "split_maps_navigation_dynamic_feature.config.arm64_v8a.apk",
      "Native libraries",
      "124.56 MB",
      0.977,
      "97.7%",
      "split_maps_navigation_dynamic_feature.config.arm64_v8a.apk, 124.56 MB, 97.7%"
    )
    row.bind(AppBundleFileRow(item, Color.RED, 0, 1))
    row.measureAndLayout(320.dp)
    val card = row.children.filterIsInstance<MaterialCardView>().single()
    val surface = card.cardBackgroundColor.getColorForState(card.drawableState, card.cardBackgroundColor.defaultColor)
    assertTrue(surface != context.getColorByAttr(MaterialR.attr.colorSurfaceContainerLow))
    val cardBounds = row.boundsOf(card)
    assertTrue(Rect(0, 0, row.width, row.height).contains(cardBounds))
    val labels = row.descendants.filterIsInstance<TextView>().associateBy { it.text.toString() }
    val leftBounds = listOf(item.nameText, item.kindText).map { row.boundsOf(labels.getValue(it)) }
    val valueBounds = listOf(item.sizeText, item.percentText).map { value ->
      val text = labels.getValue(value)
      val bounds = row.boundsOf(text)
      val layout = text.layout
      assertTrue("$value must fit within the card", cardBounds.contains(bounds))
      assertTrue("$value overlaps a label", leftBounds.none { Rect.intersects(it, bounds) })
      assertTrue(layout.lineCount > 0)
      assertEquals(value.length, layout.getLineEnd(layout.lineCount - 1))
      for (line in 0 until layout.lineCount) {
        assertEquals("$value is ellipsized", 0, layout.getEllipsisCount(line))
        val availableWidth = text.width - text.compoundPaddingLeft - text.compoundPaddingRight
        assertTrue("$value exceeds the text width", layout.getLineMax(line) <= availableWidth + 1)
      }
      assertTrue("$value exceeds the text height", layout.height <= text.height - text.compoundPaddingTop - text.compoundPaddingBottom)
      bounds
    }
    assertFalse(Rect.intersects(valueBounds.first(), valueBounds.last()))
  }

  @Test
  fun snapshotMessagesKeepGeometryInPageAndSheet() = instrumentation.runOnMainSync {
    val context = ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme)
    val sheet = SnapshotNoDiffBSView(context)
    val title = SnapshotTitleDisplayData("App", "package", "1", null, "")
    listOf(
      Triple(SnapshotNoDiffMode.New, R.drawable.ic_yes, R.string.snapshot_detail_new_install_title),
      Triple(SnapshotNoDiffMode.Deleted, R.drawable.ic_no, R.string.snapshot_detail_deleted_title)
    ).forEach { (mode, icon, message) ->
      sheet.render(SnapshotNoDiffRenderState(title, mode))
      val page = FrameLayout(context).apply { addView(SnapshotPackageChangeView(context, icon, message)) }
      listOf(page, sheet).forEach { parent ->
        parent.measureAndLayout()
        val state = parent.children.filterIsInstance<SnapshotPackageChangeView>().single()
        val image = state.getChildAt(0)
        val text = state.getChildAt(1) as TextView
        assertEquals(context.getString(message), text.text)
        assertEquals(150.dp, image.width)
        assertEquals(state.width / 8, state.paddingTop)
        assertEquals(state.width / 2f, image.left + image.width / 2f, 0.5f)
        assertEquals(image.bottom + 16.dp, text.top)
        assertEquals(text.bottom + state.paddingBottom, state.height)
      }
    }
    sheet.render(SnapshotNoDiffRenderState(title, SnapshotNoDiffMode.NothingChanged))
    sheet.measureAndLayout()
    val empty = sheet.children.filterIsInstance<SnapshotEmptyView>().single()
    val content = empty.getChildAt(0) as LinearLayout
    val emptyImage = content.getChildAt(0)
    assertEquals(sheet.width - sheet.paddingStart - sheet.paddingEnd, empty.width)
    assertEquals(sheet.width / 2f, empty.left + content.left + emptyImage.left + emptyImage.width / 2f, 0.5f)
    assertEquals(sheet.width / 2f, empty.left + content.left + empty.text.left + empty.text.width / 2f, 0.5f)
  }

  @Test
  fun installSectionsKeepCardBoundsCopyAndHiddenHeight() = instrumentation.runOnMainSync {
    val context = ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme)
    val sheet = AppInstallSourceBottomSheetView(context)
    sheet.bind(
      AppInstallSourceBottomSheetDisplay(null, null, AppInstalledTimeDisplayData("2024", "2026"), DexFileOptimizationInfo("speed", "install"))
    ) {}
    sheet.measureAndLayout()
    val expandedHeight = sheet.height
    val sections = sheet.descendants.filterIsInstance<AppInstallDetailSectionView>().toList()
    assertEquals(2, sections.size)
    sections.forEach { section ->
      val title = section.getChildAt(0)
      val card = section.children.filterIsInstance<MaterialCardView>().single()
      assertEquals(sheet.width - sheet.paddingStart - sheet.paddingEnd, card.width)
      assertEquals(sheet.paddingLeft, sheet.boundsOf(section).left)
      assertEquals(section.width, card.width)
      assertEquals(title.bottom + 8.dp, card.top)
      assertEquals(card.bottom, section.height)
      assertTrue(card.isLongClickable)
      assertFalse(card.getChildAt(0).isLongClickable)
      assertTrue(card.performLongClick())
    }
    sheet.bind(AppInstallSourceBottomSheetDisplay(null, null, null, null)) {}
    sheet.measureAndLayout()
    assertTrue(sheet.height < expandedHeight)
    assertTrue(sections.all { it.visibility == View.GONE })
  }

  @Test
  fun installSourceScrollsToDexoptWithFixedHeaderInShortWindows() = instrumentation.runOnMainSync {
    val context = ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme)
    val sheet = AppInstallSourceBottomSheetView(context)
    val unknown = AppInstallSourceItemContent.Status(null, "Unknown", "Shell or uninstalled app")
    sheet.bind(
      AppInstallSourceBottomSheetDisplay(
        AppInstallSourceItemDisplay("Requester", unknown, "Requester, Unknown", null),
        AppInstallSourceItemDisplay("Installer", unknown, "Installer, Unknown", null),
        AppInstalledTimeDisplayData("2024", "2026"),
        DexFileOptimizationInfo("speed-profile", "bg-dexopt")
      )
    ) {}
    sheet.measure(
      View.MeasureSpec.makeMeasureSpec(568.dp, View.MeasureSpec.EXACTLY),
      View.MeasureSpec.makeMeasureSpec(320.dp, View.MeasureSpec.AT_MOST)
    )
    sheet.layout(0, 0, sheet.measuredWidth, sheet.measuredHeight)
    val header = sheet.boundsOf(sheet.getHeaderView())
    val dex = sheet.descendants.filterIsInstance<AppDexoptItemView>().single()
    val viewport = checkNotNull(sheet.descendants.filterIsInstance<ViewGroup>().firstOrNull { it.canScrollVertically(1) }) {
      "Installation details must scroll in a 320dp-tall window"
    }
    assertTrue(sheet.height <= 320.dp)
    assertTrue(dex.height > 0 && sheet.boundsOf(dex).bottom > sheet.height - sheet.paddingBottom)
    viewport.scrollTo(0, viewport.getChildAt(0).height)
    assertTrue(viewport.canScrollVertically(-1))
    assertFalse(viewport.canScrollVertically(1))
    assertEquals(header, sheet.boundsOf(sheet.getHeaderView()))
    val visibleDex = sheet.boundsOf(dex)
    assertTrue(visibleDex.top >= header.bottom)
    assertTrue(visibleDex.bottom <= sheet.height - sheet.paddingBottom)
  }

  @Test
  fun installSourceDefaultIconUsesSystemIconPlaceholder() = instrumentation.runOnMainSync {
    val context = ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme)
    val view = AppInstallSourceItemView(context)
    val unknown = AppInstallSourceItemContent.Status(null, "Unknown", "Shell or uninstalled app")
    fun bind(content: AppInstallSourceItemContent) {
      view.bind(AppInstallSourceItemDisplay("Title", content, "Description", null)) {}
      view.measureAndLayout(272.dp)
    }
    bind(unknown)
    val card = view.children.filterIsInstance<AppItemView>().single()
    val icon = checkNotNull(card.findViewById<ImageView>(R.id.install_source_icon))
    val expected = requireNotNull(AppIconPlaceholder.newDrawable(context)).toBitmap(96, 96)
    assertTrue(expected.sameAs(icon.drawable.toBitmap(96, 96)))
    assertEquals(View.GONE, card.container.visibility)
    val compactHeight = card.height
    bind(AppInstallSourceItemContent.ShizukuPrompt("Shizuku", "Usage", "Grant permission"))
    assertEquals(View.VISIBLE, card.container.visibility)
    assertEquals("Grant permission", card.container.versionInfo.text.toString())
    bind(AppInstallSourceItemContent.Status(R.drawable.ic_install_source_unknown, "store.package"))
    assertTrue(icon.imageTintList != null)
    val androidLogo = com.absinthe.lc.rulesbundle.R.drawable.ic_lib_android
    bind(AppInstallSourceItemContent.Status(androidLogo, "Factory", "System image"))
    assertTrue(icon.imageTintList == null && icon.background == null)
    assertEquals(0, icon.paddingLeft + icon.paddingTop + icon.paddingRight + icon.paddingBottom)
    val expectedLogo = requireNotNull(context.getDrawable(androidLogo)).toBitmap(96, 96)
    assertTrue(expectedLogo.sameAs(icon.drawable.toBitmap(96, 96)))
    bind(unknown)
    assertTrue(expected.sameAs(icon.drawable.toBitmap(96, 96)))
    assertTrue(icon.imageTintList == null && icon.background == null)
    assertEquals(View.GONE, card.container.visibility)
    assertEquals(compactHeight, card.height)
  }

  @Test
  fun featureLabelViewUsesFitXyScaleType() = instrumentation.runOnMainSync {
    val context = ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme)
    val view = FeatureLabelView(context)
    assertEquals(ImageView.ScaleType.FIT_XY, view.scaleType)
  }

  @Test
  fun xmlAdapterKeepsSelectableTextAndTrailingRow() = instrumentation.runOnMainSync {
    val context = ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme)
    val view = XmlBottomSheetView(context)
    view.setText("<manifest />")
    val list = view.children.filterIsInstance<BottomSheetRecyclerView>().single()
    view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY))
    view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    assertEquals(2, list.adapter!!.itemCount)
    val text = list.getChildAt(0) as TextView
    assertEquals("<manifest />", text.text.toString())
    assertTrue(text.isTextSelectable)
  }

  @Test
  fun snapshotTitleKeepsTextAccessibilityAndCopyPolicyWhenRebound() = instrumentation.runOnMainSync {
    val context = ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme)
    val title = SnapshotTitleView(context)
    val data = SnapshotTitleDisplayData(
      "App",
      "com.example.app",
      "1 → 2",
      SnapshotTitlePackageSizeData("10 MB → 12 MB", 5),
      "Target: 35 → 37"
    )
    title.render(data)
    title.measureAndLayout()
    assertEquals(data.appName, title.appNameView.text.toString())
    assertEquals(data.packageName, title.packageNameView.text.toString())
    assertEquals(data.versionInfo, title.versionInfoView.text.toString())
    assertEquals(data.packageSize!!.text, title.packageSizeView.text.toString())
    assertEquals(data.apis, title.apisView.text.toString())
    assertEquals(data.appName, title.getChildAt(0).contentDescription)
    val primaryTextViews = listOf(title.appNameView, title.packageNameView, title.versionInfoView)
    assertTrue(primaryTextViews.all { it.isLongClickable })
    assertTrue(title.versionInfoView.bottom <= title.apisView.top)
    assertTrue(title.apisView.bottom <= title.packageSizeView.top)
    assertEquals(title.versionInfoView.left, title.apisView.left)
    assertEquals(title.apisView.left, title.packageSizeView.left)
    val icon = title.getChildAt(0)
    assertTrue(kotlin.math.abs(icon.top + icon.height / 2 - (title.appNameView.top + title.packageNameView.bottom) / 2) <= 1)
    title.render(data.copy(packageSize = null, apis = ""))
    assertEquals(View.GONE, title.packageSizeView.visibility)
    assertEquals(View.GONE, title.apisView.visibility)
    title.render(data)
    assertTrue(primaryTextViews.all { it.isLongClickable })
    val sheet = SnapshotNoDiffBSView(context)
    sheet.render(SnapshotNoDiffRenderState(data, SnapshotNoDiffMode.NothingChanged))
    val sheetTitle = sheet.children.filterIsInstance<SnapshotTitleView>().single()
    assertFalse(sheetTitle.appNameView.isLongClickable)
    assertFalse(sheetTitle.packageNameView.isLongClickable)
    assertFalse(sheetTitle.versionInfoView.isLongClickable)
  }

  private val Int.dp: Int get() = (this * instrumentation.targetContext.resources.displayMetrics.density + 0.5f).toInt()

  private fun ViewGroup.boundsOf(child: View) = Rect(0, 0, child.width, child.height).also {
    offsetDescendantRectToMyCoords(child, it)
  }

  private fun View.measureAndLayout(width: Int = 1080) {
    measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
    layout(0, 0, measuredWidth, measuredHeight)
  }
}
