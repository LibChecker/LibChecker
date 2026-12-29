package com.absinthe.libchecker.services

import android.content.ComponentName
import android.graphics.Bitmap
import android.os.UserHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.lc.rulesbundle.R as RuleR
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.data.monitor.MonitorCatalog
import com.absinthe.libchecker.data.monitor.monitorSnapshot
import com.absinthe.libchecker.domain.monitor.MonitorRuleResolver
import com.absinthe.libchecker.domain.rules.AndroidRuleIcon
import com.absinthe.libchecker.domain.rules.RuleInfo
import com.absinthe.libchecker.domain.rules.iconRes
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.rulesbundle.LCRules
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BadgeRendererInstrumentedTest {
  @Test
  fun remoteSnapshotRetainsLocalizedMatchesAfterClosingSharedMemory() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    for (language in listOf("zh", "en")) {
      val snapshot = monitorSnapshot(context, language).use { MonitorCatalog.read(it) }
      for ((name, type) in listOf("libflutter.so" to NATIVE, "com.tencent.android.tpush.service.XGVipPushService" to SERVICE)) {
        val expected = requireNotNull(LCRules.getRule(name, type, true, language))
        val actual = requireNotNull(snapshot.getRule(name, type, true))
        assertEquals(expected.label, actual.label)
        assertEquals(expected.iconRes, actual.iconRes)
        assertEquals(expected.isSimpleColorIcon, actual.isSimpleColorIcon)
      }
    }
  }

  @Test
  fun directClassMatchRequiresAnAccessibleProfile() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val snapshot = monitorSnapshot(context, "en").use { MonitorCatalog.read(it) }
    val service = ComponentName("sample", "com.tencent.android.tpush.service.XGVipPushService")
    val work = UserHandle.getUserHandleForUid(1000000)
    val resolver = MonitorRuleResolver(snapshot, context.packageManager, 0, arrayOf(work))
    val own = requireNotNull(resolver.resolve(service, 0, SERVICE))
    assertEquals(own, resolver.resolve(service, 10, SERVICE))
    assertEquals(null, resolver.resolve(service, 11, SERVICE))
  }

  @Test
  fun lateTimingChangesOnlyTheNativeSubtitleWithoutResizing() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val renderer = BadgeRenderer(context)
    val rule = RuleInfo("liba.so", NATIVE, "SDK", AndroidRuleIcon(RuleR.drawable.ic_sdk_placeholder, true))
    val badge = ComponentBadge(ComponentName(context.packageName, rule.libName), rule, NATIVE, 0)
    val width = 240.dp
    val plain = renderer.render(badge, width)
    val timed = renderer.render(badge.copy(durationNs = 1_297_000), width)
    fun aboveSubtitle(frame: Bitmap) = Bitmap.createBitmap(frame, 0, 0, frame.width, 65.dp)
    assertEquals(plain.width, timed.width)
    assertEquals(plain.height, timed.height)
    assertTrue(aboveSubtitle(plain).sameAs(aboveSubtitle(timed)))
    assertFalse(plain.sameAs(timed))
    fun center(frame: Bitmap, rows: IntRange): Float {
      val pixels = (frame.width - 110.dp until frame.width).filter { x -> rows.any { y -> frame.getPixel(x, y) != 0 } }
      return (pixels.first() + pixels.last()) / 2f
    }
    val tagCenter = center(plain, 46.dp..63.dp)
    for (ns in listOf(38_000L, 1_297_000L, 123_000_000L, 1_350_000_000L)) {
      val frame = renderer.render(badge.copy(durationNs = ns), width)
      assertEquals(tagCenter, center(frame, 68.dp..85.dp), 1.dp.toFloat())
    }
    val service = badge.copy(type = SERVICE)
    assertTrue(renderer.render(service, width).sameAs(renderer.render(service.copy(durationNs = 1_297_000), width)))
    val long = badge.copy(component = ComponentName(context.packageName, "veryLong".repeat(12) + ".so"))
    val clipped = renderer.render(long.copy(durationNs = 1_297_000), width)
    fun timingRegion(frame: Bitmap): Bitmap {
      val middle = center(frame, 46.dp..63.dp).toInt()
      return Bitmap.createBitmap(frame, middle - 20.dp, 66.dp, 40.dp, 24.dp)
    }
    assertTrue(timingRegion(timed).sameAs(timingRegion(clipped)))
    assertFalse(timingRegion(timed).sameAs(timingRegion(plain)))
  }

  @Test
  fun movingAnIconFromTheMainRowToTheHeaderPreservesPixels() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val renderer = BadgeRenderer(context)
    val first = RuleInfo("libxml2.so", NATIVE, "libxml2", AndroidRuleIcon(RuleR.drawable.ic_sdk_placeholder, true))
    val next = RuleInfo("libsample.so", NATIVE, "Sample", AndroidRuleIcon(RuleR.drawable.ic_lib_firebase, false))
    val badge = ComponentBadge(ComponentName(context.packageName, first.libName), first, NATIVE, android.os.Process.myUid() / 100000)
    val grouped = badge.copy(
      component = ComponentName(context.packageName, next.libName),
      rule = next,
      others = listOf(first)
    )
    val width = context.resources.displayMetrics.widthPixels
    val sequence = listOf(
      badge,
      grouped,
      grouped.copy(others = listOf(first.copy(icon = AndroidRuleIcon(first.iconRes, false)))),
      grouped.copy(component = ComponentName(context.packageName, "veryLongLibraryName".repeat(12) + ".so")),
      badge
    )
    val frames = sequence.map { renderer.render(it, width) }
    // The overlay retains old frames during transitions, including after a width change.
    for ((state, frame) in sequence.zip(frames)) {
      val expected = BadgeRenderer(context).render(state, width)
      assertTrue("Rendering changed for ${state.rule.libName} with ${state.others.size} header icons", expected.sameAs(frame))
    }
  }
}
