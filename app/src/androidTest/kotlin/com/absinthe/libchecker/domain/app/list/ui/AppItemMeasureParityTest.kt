package com.absinthe.libchecker.domain.app.list.ui

import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.TextView
import androidx.core.view.marginStart
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.app.list.ui.view.AppItemView
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppItemMeasureParityTest {
  @Test
  fun shortEllipsizedAndMultilineRowsKeepReferenceTextGeometry() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    instrumentation.runOnMainSync {
      for (fontScale in listOf(1f, 1.5f)) {
        val device = instrumentation.targetContext
        val config = Configuration(device.resources.configuration).apply { this.fontScale = fontScale }
        val context = ContextThemeWrapper(device.createConfigurationContext(config), R.style.AppTheme)
        for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
          val row = AppItemView.AppItemContainerView(context)
          row.layoutDirection = direction
          row.setPaddingRelative(16, 8, 16, 8)
          val iconWidth = context.resources.getDimensionPixelSize(R.dimen.app_icon_size)
          for (sample in listOf("", "应用", "العربية 012 " + "很长的应用名.apk. ".repeat(10))) {
            row.setAppName(sample)
            row.setPackageName(sample)
            row.setVersionInfo(sample)
            row.setAbiInfo(sample)
            row.setChips(listOf("ABI", "测试"))
            for (maxLines in listOf(1, Int.MAX_VALUE)) {
              row.packageName.maxLines = maxLines
              row.versionInfo.maxLines = maxLines
              for (columnWidth in listOf(0, 1, iconWidth, iconWidth * 4)) {
                for (text in listOf(row.appName, row.packageName, row.versionInfo, row.abiInfo)) text.forceLayout()
                row.forceLayout()
                val width = row.paddingStart + row.paddingEnd + iconWidth + row.appName.marginStart + columnWidth
                row.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), 0)
                row.layout(0, 0, width, row.measuredHeight)
                for (text in listOf(row.appName, row.packageName, row.versionInfo, row.abiInfo)) {
                  val got = geometry(text)
                  val wrap = View.MeasureSpec.makeMeasureSpec(0x3ffffffe, View.MeasureSpec.AT_MOST)
                  text.forceLayout()
                  text.measure(wrap, wrap)
                  if (text.measuredWidth > columnWidth) {
                    text.measure(View.MeasureSpec.makeMeasureSpec(columnWidth, View.MeasureSpec.EXACTLY), wrap)
                  }
                  assertEquals("font=$fontScale dir=$direction width=$columnWidth maxLines=$maxLines", geometry(text), got)
                }
              }
            }
          }
        }
      }
    }
  }

  private fun geometry(view: TextView): List<Int> {
    val layout = requireNotNull(view.layout)
    return buildList {
      add(view.measuredWidth)
      add(view.measuredHeight)
      add(view.baseline)
      add(layout.lineCount)
      for (line in 0 until layout.lineCount) {
        add(layout.getLineEnd(line))
        add(layout.getEllipsisStart(line))
        add(layout.getEllipsisCount(line))
      }
    }
  }
}
