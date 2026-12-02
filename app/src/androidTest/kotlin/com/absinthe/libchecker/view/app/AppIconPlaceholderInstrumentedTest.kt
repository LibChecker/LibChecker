package com.absinthe.libchecker.view.app

import android.content.pm.PackageInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.BitmapImage
import coil3.SingletonImageLoader
import coil3.asImage
import coil3.memory.MemoryCache
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.result
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.app.list.model.AppListItemIconDisplay
import com.absinthe.libchecker.domain.app.list.ui.view.AppItemView
import com.absinthe.libchecker.domain.snapshot.track.ui.TrackActivity
import com.absinthe.libchecker.utils.apk.PackageIconKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppIconPlaceholderInstrumentedTest {

  @Test
  fun packageIconUsesTheListPlaceholderCacheKey() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    val request = ImageRequest.Builder(context).data(info).size(96, 96).build()
    val result = runBlocking { SingletonImageLoader.get(context).execute(request) }
    assertTrue(result is SuccessResult)
    val key = requireNotNull(PackageIconKey.create(info, context)).value
    assertEquals(key, AppListItemIconDisplay.create(context, info.packageName, info)?.key?.value)
    assertEquals(key, (result as SuccessResult).memoryCacheKey?.key)
  }

  @Test
  fun recycledRowShowsCachedReplacementWithoutWaitingForAttachment() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme)
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    val cache = requireNotNull(SingletonImageLoader.get(context).memoryCache)
    val size = context.resources.getDimensionPixelSize(R.dimen.app_icon_size)
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val replacement = AppListItemIconDisplay(info, PackageIconKey("test.homeIcon.replacement", size))
    val cacheKey = MemoryCache.Key(replacement.key.forDisplay(context, size))
    cache[cacheKey] = MemoryCache.Value(bitmap.asImage())
    try {
      instrumentation.runOnMainSync {
        val row = AppItemView.AppItemContainerView(context)
        val placeholder = row.icon.drawable
        row.setIconDisplay(AppListItemIconDisplay(info, PackageIconKey("test.homeIcon.pending", size)))
        row.setIconDisplay(replacement)
        val shown = row.icon.drawable as BitmapDrawable
        assertSame(bitmap, shown.bitmap)
        row.setIconDisplay(replacement)
        assertSame(shown, row.icon.drawable)
        row.setIconDisplay(null)
        assertSame(placeholder, row.icon.drawable)
      }
    } finally {
      cache.remove(cacheKey)
    }
  }

  @Test
  fun sameVersionReplacementAndDensityChangesUseFreshBitmaps() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    val loader = SingletonImageLoader.get(context)
    val keys = mutableListOf<String>()
    for (dpi in listOf(160, 320, 320)) {
      val config = Configuration(context.resources.configuration).apply { densityDpi = dpi }
      val display = context.createConfigurationContext(config)
      val size = display.resources.getDimensionPixelSize(R.dimen.app_icon_size)
      val request = ImageRequest.Builder(display).data(info).size(size).build()
      val result = runBlocking { loader.execute(request) } as SuccessResult
      val key = requireNotNull(result.memoryCacheKey).key
      assertEquals(size, result.image.width)
      assertEquals(size, result.image.height)
      assertEquals(requireNotNull(PackageIconKey.create(info, context)).forDisplay(display, size), key)
      keys.add(key)
      if (keys.size == 2) info.lastUpdateTime++
    }
    assertEquals(3, keys.distinct().size)
  }

  @Test
  fun dayAndNightRowsSelectTheirOwnCachedBitmapsFromTheSameModel() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    val loader = SingletonImageLoader.get(context)
    val displays = listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES).map { mode ->
      val config = Configuration(context.resources.configuration).apply {
        uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
      }
      ContextThemeWrapper(context.createConfigurationContext(config), R.style.AppTheme)
    }
    val model = requireNotNull(AppListItemIconDisplay.create(displays.first(), info.packageName, info))
    val bitmaps = displays.map { display ->
      val size = display.resources.getDimensionPixelSize(R.dimen.app_icon_size)
      val result = runBlocking { loader.execute(ImageRequest.Builder(display).data(info).size(size).build()) } as SuccessResult
      assertEquals(model.key.forDisplay(display, size), result.memoryCacheKey?.key)
      (result.image as BitmapImage).bitmap
    }
    assertNotSame(bitmaps[0], bitmaps[1])
    instrumentation.runOnMainSync {
      displays.forEachIndexed { index, display ->
        val row = AppItemView.AppItemContainerView(display)
        row.setIconDisplay(model)
        assertSame(bitmaps[index], (row.icon.drawable as BitmapDrawable).bitmap)
      }
    }
  }

  @Test
  fun bindingMissingItemDisposesFailedRequestBeforeReattachment() {
    ActivityScenario.launch(TrackActivity::class.java).use { scenario ->
      lateinit var row: AppItemView.AppItemContainerView
      lateinit var parent: FrameLayout
      scenario.onActivity { activity ->
        parent = activity.findViewById(android.R.id.content)
        row = AppItemView.AppItemContainerView(activity)
        parent.addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        row.setIconDisplay(AppListItemIconDisplay(PackageInfo(), PackageIconKey("test.invalid", 1)))
      }
      val deadline = SystemClock.uptimeMillis() + 5_000
      var failed = false
      while (!failed && SystemClock.uptimeMillis() < deadline) {
        scenario.onActivity { failed = row.icon.result is ErrorResult }
        if (!failed) SystemClock.sleep(10)
      }
      assertTrue("invalid PackageInfo request must have failed", failed)
      scenario.onActivity {
        row.setIconDisplay(null)
        assertNull(row.icon.result)
        parent.removeView(row)
        parent.addView(row)
        assertNull(row.icon.result)
        parent.removeView(row)
      }
    }
  }

  @Test
  fun registeredDecoderLoadsStatisticSvg() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val svg = """<svg xmlns="http://www.w3.org/2000/svg" width="16" height="16"><rect width="16" height="16"/></svg>"""
    val request = ImageRequest.Builder(context).data(svg.toByteArray()).size(16, 16).build()
    val result = runBlocking { SingletonImageLoader.get(context).execute(request) }
    assertTrue(result is SuccessResult)
    assertTrue((result as SuccessResult).image.width > 0)
  }

  @Test
  fun placeholderLoadsResourceDrawable() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val drawable = AppIconPlaceholder.newDrawable(context)

    assertNotNull(drawable)
    assertTrue(drawable!!.intrinsicWidth > 0)
    assertTrue(drawable.intrinsicHeight > 0)
  }
}
