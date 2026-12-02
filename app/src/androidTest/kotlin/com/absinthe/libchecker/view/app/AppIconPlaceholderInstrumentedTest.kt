package com.absinthe.libchecker.view.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import kotlinx.coroutines.runBlocking
import me.zhanghai.android.appiconloader.AppIconLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
    assertEquals(AppIconLoader.getIconKey(info, context), (result as SuccessResult).memoryCacheKey?.key)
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
