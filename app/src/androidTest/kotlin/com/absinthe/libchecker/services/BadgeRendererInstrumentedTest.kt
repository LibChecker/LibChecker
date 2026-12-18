package com.absinthe.libchecker.services

import android.content.ComponentName
import android.os.UserHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.lc.rulesbundle.R as RuleR
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.data.monitor.MonitorCatalog
import com.absinthe.libchecker.data.monitor.monitorSnapshot
import com.absinthe.libchecker.domain.monitor.MonitorRuleResolver
import com.absinthe.rulesbundle.LCRules
import com.absinthe.rulesbundle.Rule
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
  fun movingAnIconFromTheMainRowToTheHeaderPreservesPixels() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val renderer = BadgeRenderer(context)
    val first = Rule("libxml2.so", NATIVE, "libxml2", RuleR.drawable.ic_sdk_placeholder, null, null, true)
    val next = Rule("libsample.so", NATIVE, "Sample", RuleR.drawable.ic_lib_firebase, null, null, false)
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
      grouped.copy(others = listOf(first.copy(isSimpleColorIcon = false))),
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
