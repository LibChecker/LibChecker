package com.absinthe.libchecker.domain.app.detail.ui.view

import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.text.Spanned
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.R
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.app.detail.header.AppDetailHeaderExtraInfo
import com.absinthe.libchecker.domain.app.detail.header.AppDetailHeaderTitleData
import com.absinthe.libchecker.domain.app.detail.header.DetailHeaderExtraInfoState
import com.absinthe.libchecker.domain.app.detail.header.DetailHeaderRenderState
import com.absinthe.libchecker.domain.app.detail.ui.DetailHeaderBinder
import com.absinthe.libchecker.domain.app.detail.ui.adapter.node.AbiLabelNode
import com.absinthe.libchecker.domain.snapshot.track.ui.TrackActivity
import com.absinthe.libchecker.view.CollapsedToolbarView
import com.absinthe.libchecker.view.span.CenterAlignImageSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DetailsTitleAccessibilityInstrumentedTest {
  @Test
  fun onlyTheSplitSizeOpensTheSheetEvenAfterRebinding() {
    withAttachedContainer { parent ->
      val context = ContextThemeWrapper(parent.context, R.style.AppTheme)
      val title = DetailsTitleView(context)
      parent.addView(title)
      var opened = 0
      val binder = DetailHeaderBinder(title, CollapsedToolbarView(context), parent, {}, { opened++ })
      val info = AppDetailHeaderExtraInfo("37", "32", "37", "125 MB", hasSplits = true, sharedUserId = "com.example")
      val state = DetailHeaderRenderState(
        renderId = 0,
        title = AppDetailHeaderTitleData("com.example", "Example", "Example", "1.0", false),
        extraInfo = DetailHeaderExtraInfoState.Android(info)
      )
      val text = title.extraInfoView
      fun tapOffset(offset: Int, longPress: Boolean = false) {
        title.measure(View.MeasureSpec.makeMeasureSpec(parent.width, View.MeasureSpec.EXACTLY), 0)
        title.layout(0, 0, title.measuredWidth, title.measuredHeight)
        assertTrue(offset >= 0)
        val layout = text.layout
        val line = layout.getLineForOffset(offset)
        val x = (layout.getPrimaryHorizontal(offset) + layout.getPrimaryHorizontal(offset + 1)) / 2 + text.totalPaddingLeft
        val y = (layout.getLineTop(line) + layout.getLineBottom(line)) * 0.5f + text.totalPaddingTop
        val time = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
          val event = MotionEvent.obtain(time, time, action, x, y, 0)
          text.dispatchTouchEvent(event)
          event.recycle()
          if (action == MotionEvent.ACTION_DOWN && longPress) assertTrue(text.performLongClick())
        }
      }
      for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
        title.layoutDirection = direction
        binder.bind(state, null)
        val before = opened
        val spanned = text.text as Spanned
        val icon = spanned.getSpans(0, spanned.length, CenterAlignImageSpan::class.java).single()
        assertTrue(icon.drawable.isAutoMirrored)
        assertEquals(direction, icon.drawable.layoutDirection)
        val iconIndex = spanned.getSpanStart(icon)
        val expectedCopy = "sharedUserId = com.example\nTarget: 37 Min: 32 Compile: 37 Size: ∑ 125 MB"
        assertEquals(expectedCopy, spanned.toString().trimEnd())
        tapOffset(spanned.indexOf("Target"))
        tapOffset(spanned.indexOf("sharedUserId"))
        assertEquals(before, opened)
        tapOffset(spanned.indexOf("125"))
        tapOffset(iconIndex)
        assertEquals(before + 2, opened)
        tapOffset(iconIndex, longPress = true)
        assertEquals(before + 2, opened)
        val clipboard = requireNotNull(context.getSystemService(ClipboardManager::class.java))
        assertEquals(expectedCopy, clipboard.primaryClip?.getItemAt(0)?.text?.toString())

        binder.bind(state.copy(extraInfo = DetailHeaderExtraInfoState.Android(info.copy(hasSplits = false))), null)
        tapOffset(text.text.indexOf("125"))
        assertFalse(text.text.contains("∑"))
        assertEquals(before + 2, opened)
      }
      binder.bind(state.copy(extraInfo = DetailHeaderExtraInfoState.Harmony("12", "10", "com.example")), null)
      assertEquals("jointUserId = com.example\nTarget: 12 Min: 10", text.text.toString())
    }
  }

  @Test
  fun badgesAreSeparateSpeakingNodesWithScreenBoundsInBothDirections() {
    withAttachedContainer { parent ->
      val context = ContextThemeWrapper(parent.context, R.style.AppTheme)
      val abis = listOf(
        Constants.ARMV8, Constants.ARMV7, Constants.ARMV5, Constants.X86_64,
        Constants.X86, Constants.MIPS64, Constants.MIPS, Constants.RISCV64,
        Constants.RISCV32, Constants.MULTI_ARCH
      )
      for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
        for (tinted in listOf(false, true)) {
          var clicks = 0
          val title = DetailsTitleView(context).apply {
            layoutDirection = direction
            appNameView.text = "Example"
            packageNameView.text = "com.example"
            versionInfoView.text = "1.0"
            extraInfoView.text = "Size: 10 MB"
            setAbiLabels(
              abis.mapIndexed { index, abi ->
                AbiLabelNode(
                  abi = abi,
                  active = index % 2 == 0,
                  contentDescription = "ABI $abi",
                  is64Bit = index % 2 == 0,
                  action = if (abi == Constants.MULTI_ARCH) ({ clicks++ }) else null
                )
              },
              tintAbiLabels = tinted
            )
          }
          parent.addView(title)
          val badges = title.getChildAt(title.childCount - 1) as ViewGroup
          assertTrue(title.isAttachedToWindow)
          assertTrue(badges.getChildAt(0).isAttachedToWindow)
          // Exercise wrapping as well as the ordinary single-badge case below.
          val width = (240 * context.resources.displayMetrics.density).toInt()
          title.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), 0)
          title.layout(0, 0, title.measuredWidth, title.measuredHeight)
          assertTrue(badges.top >= title.extraInfoView.bottom)
          val firstBadge = badges.getChildAt(0)
          assertTrue(badges.getChildAt(abis.lastIndex).top >= firstBadge.bottom)
          if (direction == View.LAYOUT_DIRECTION_RTL) {
            assertEquals(title.appNameView.right, badges.right)
            assertEquals(badges.width - badges.paddingStart, firstBadge.right)
          } else {
            assertEquals(title.appNameView.left, badges.left)
            assertEquals(badges.paddingStart, firstBadge.left)
          }
          for (index in abis.indices) {
            val badge = badges.getChildAt(index)
            val node = AccessibilityNodeInfoCompat.wrap(badge.createAccessibilityNodeInfo())
            assertEquals("ABI ${abis[index]}", node.contentDescription.toString())
            // A description alone lets TalkBack absorb this into a focusable ancestor.
            assertTrue(node.isScreenReaderFocusable)
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_YES, badge.importantForAccessibility)
            assertEquals(index % 2 == 0, badge.alpha == 1f)
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            val location = IntArray(2)
            badge.getLocationOnScreen(location)
            assertEquals(Rect(location[0], location[1], location[0] + badge.width, location[1] + badge.height), bounds)
            assertEquals((42 * context.resources.displayMetrics.density + 0.5f).toInt(), bounds.width())
            assertEquals((28 * context.resources.displayMetrics.density + 0.5f).toInt(), bounds.height())
            val titleLocation = IntArray(2)
            title.getLocationOnScreen(titleLocation)
            bounds.offset(-titleLocation[0], -titleLocation[1])
            assertTrue(bounds.top >= title.extraInfoView.bottom)
            assertFalse(bounds.contains(title.iconView.left, title.iconView.top))
            assertEquals(abis[index] == Constants.MULTI_ARCH, node.isClickable)
          }
          badges.getChildAt(abis.lastIndex).performClick()
          assertEquals(1, clicks)
          for (visibility in listOf(View.INVISIBLE, View.GONE)) {
            val hiddenBadge = badges.getChildAt(0)
            hiddenBadge.visibility = visibility
            val accessibleChildren = ArrayList<View>()
            badges.addChildrenForAccessibility(accessibleChildren)
            assertFalse(accessibleChildren.contains(hiddenBadge))
            assertTrue(accessibleChildren.contains(badges.getChildAt(1)))
          }
          title.setAbiLabels(listOf(AbiLabelNode(Constants.ARMV8, true, "arm64-v8a", true)), tinted)
          assertEquals(1, badges.childCount)
          assertTrue(AccessibilityNodeInfoCompat.wrap(badges.getChildAt(0).createAccessibilityNodeInfo()).isScreenReaderFocusable)
          title.setAbiLabels(emptyList(), tinted)
          assertEquals(0, badges.childCount)
          parent.removeView(title)
        }
      }
    }
  }

  @Test
  fun abiBadgeFitsWhenTheWholeRowIsNarrowerThanOneBadge() {
    withAttachedContainer { parent ->
      val context = ContextThemeWrapper(parent.context, R.style.AppTheme)
      val title = DetailsTitleView(context)
      parent.addView(title)
      title.setAbiLabels(listOf(AbiLabelNode(Constants.ARMV8, true, "arm64-v8a", true)), false)
      val row = title.getChildAt(title.childCount - 1) as ViewGroup
      val badge = row.getChildAt(0)
      val width = (30 * context.resources.displayMetrics.density).toInt()
      for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
        row.layoutDirection = direction
        row.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        row.layout(0, 0, width, row.measuredHeight)
        val params = badge.layoutParams as ViewGroup.MarginLayoutParams
        assertTrue(badge.width > 0)
        assertEquals(params.leftMargin, badge.left)
        assertEquals(width - params.rightMargin, badge.right)
      }
    }
  }

  private fun withAttachedContainer(block: (FrameLayout) -> Unit) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val activity = instrumentation.startActivitySync(
      Intent(instrumentation.targetContext, TrackActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )
    try {
      lateinit var parent: FrameLayout
      instrumentation.runOnMainSync {
        parent = FrameLayout(activity)
        activity.addContentView(
          parent,
          ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
      }
      instrumentation.waitForIdleSync()
      instrumentation.runOnMainSync {
        // View.includeForAccessibility() excludes every child without window attachment.
        assertTrue(parent.isAttachedToWindow)
        assertTrue(parent.width > 0 && parent.height > 0)
        block(parent)
      }
    } finally {
      instrumentation.runOnMainSync { activity.finish() }
    }
  }
}
