package com.absinthe.libchecker.domain.app.detail.ui

import android.content.Intent
import android.os.BadParcelableException
import android.os.Bundle
import android.os.Parcel
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager2.widget.ViewPager2
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.STATIC
import com.absinthe.libchecker.domain.app.detail.model.DetailExtraBean
import com.absinthe.libchecker.domain.app.detail.navigation.DetailTabNavigation
import com.absinthe.libchecker.domain.app.detail.navigation.detailExtra
import com.absinthe.libchecker.domain.app.detail.ui.controller.DetailTabController
import com.absinthe.libchecker.utils.OsUtils
import com.google.android.material.tabs.TabLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DetailSavedStateInstrumentedTest {
  @Test
  fun oldTaskWithoutSavedStateDropsLegacyParcelableAndKeepsPackage() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val launch = Intent(context, AppDetailActivity::class.java)
      .putExtra(Intent.EXTRA_PACKAGE_NAME, context.packageName)
      .putExtra("EXTRA_DETAIL_BEAN", DetailExtraBean(1))
    ActivityScenario.launch<AppDetailActivity>(launch).use { scenario ->
      scenario.onActivity { host ->
        assertEquals(context.packageName, host.referenceOriginPackage)
        assertTrue(!host.intent.hasExtra("EXTRA_DETAIL_BEAN"))
      }
    }
  }

  private fun oldIntent(packageName: String): Intent {
    val parcel = Parcel.obtain()
    return try {
      Intent().putExtra(Intent.EXTRA_PACKAGE_NAME, packageName)
        .putExtra("EXTRA_DETAIL_BEAN", DetailExtraBean(1))
        .writeToParcel(parcel, 0)
      parcel.setDataPosition(0)
      Intent.CREATOR.createFromParcel(parcel).apply {
        // Simulate an R8 name from a previous install that the new loader cannot resolve.
        setExtrasClassLoader(object : ClassLoader(null) {})
      }
    } finally {
      parcel.recycle()
    }
  }

  @Test
  @Suppress("DEPRECATION")
  fun incompatibleInstallNeverReadsOldExtrasEvenForTheSamePackage() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val source = context.packageName
    assertThrows(BadParcelableException::class.java) {
      oldIntent(source).getParcelableExtra<DetailExtraBean>("EXTRA_DETAIL_BEAN")
    }
    val launch = Intent(context, AppDetailActivity::class.java).putExtra(Intent.EXTRA_PACKAGE_NAME, source)
    ActivityScenario.launch<AppDetailActivity>(launch).use { scenario ->
      scenario.onActivity { host ->
        host.intent = oldIntent(source)
        val readable = host.prepareLaunch(null)
        // Pre-13 Android may discard the entire eagerly decoded Bundle.
        if (OsUtils.atLeastT()) assertTrue(readable)
        if (readable) assertEquals(source, host.referenceOriginPackage)
        assertTrue(!host.intent.hasExtra("EXTRA_DETAIL_BEAN"))
        for (previous in listOf(source, "other.package")) {
          host.intent = oldIntent(previous)
          assertTrue(host.prepareLaunch(source))
          assertEquals(source, host.referenceOriginPackage)
          assertTrue(!host.intent.hasExtra("EXTRA_DETAIL_BEAN"))
          assertNull(host.intent.detailExtra())
        }
      }
    }
  }

  @Test
  fun historyIntentsUsePrimitiveExtrasReadableWithoutAppClasses() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val launch = Intent(context, AppDetailActivity::class.java).putExtra(Intent.EXTRA_PACKAGE_NAME, context.packageName)
    ActivityScenario.launch<AppDetailActivity>(launch).use { scenario ->
      scenario.onActivity { host ->
        val extra = DetailExtraBean(3)
        val historyIntent = AppDetailLocation(host.packageName, extra).toIntent(host)
        val parcel = Parcel.obtain()
        try {
          historyIntent.writeToParcel(parcel, 0)
          parcel.setDataPosition(0)
          val restored = Intent.CREATOR.createFromParcel(parcel)
          restored.setExtrasClassLoader(object : ClassLoader(null) {})
          assertTrue(!restored.hasExtra("EXTRA_DETAIL_BEAN"))
          assertTrue(!restored.hasExtra("detail_features"))
          restored.putExtra("detail_features", Int.MAX_VALUE)
          assertEquals(extra, restored.detailExtra())
        } finally {
          parcel.recycle()
        }
      }
    }
  }

  @Test
  fun onlyMatchingInstallAndSchemaRestoreFrameworkState() {
    val legacy = Bundle().apply { putString("detail_reference_location", "obsolete") }
    assertNull(DetailSavedState.compatible(legacy, "old") { error("No compatible source") })
    val current = Bundle()
    DetailSavedState.mark(current, "old", "current.package")
    assertSame(current, DetailSavedState.compatible(current, "old") { error("Unexpected fallback") })
    var source: String? = null
    assertNull(DetailSavedState.compatible(current, "new") { source = it })
    assertEquals("current.package", source)
    current.putString("detail_state_format", "obsolete:old")
    assertNull(DetailSavedState.compatible(current, "old") {})
  }

  @Test
  fun largeHistoryKeepsNewestLocationsInBackOrderWithinParcelBudget() {
    val page = DetailPageState("source", DetailTabNavigation().locate(STATIC, "界".repeat(16000)))
    val entries = List(32) { AppDetailLocation("app$it", null, page = page) }
    val saved = DetailSavedState.history(entries)
    assertTrue(saved.size in 1 until entries.size)
    assertEquals(entries.takeLast(saved.size), saved)
    val parcel = Parcel.obtain()
    try {
      Bundle().apply { putParcelableArrayList("history", saved) }.writeToParcel(parcel, 0)
      assertTrue(parcel.dataSize() < 100 * 1024)
      parcel.setDataPosition(0)
      val restored = checkNotNull(parcel.readBundle(javaClass.classLoader))
      val history = androidx.core.os.BundleCompat.getParcelableArrayList(restored, "history", AppDetailLocation::class.java)
      assertEquals("app31", history?.last()?.packageName)
    } finally {
      parcel.recycle()
    }
    val large = page.copy(navigation = DetailTabNavigation().locate(STATIC, "x".repeat(100000)))
    assertNull(DetailSavedState.bounded(large))
    assertTrue(DetailSavedState.history(listOf(AppDetailLocation("app", null, page = large))).isEmpty())
  }

  @Test
  fun reselectingVisibleNativeCancelsDelayedStaticNavigation() {
    ActivityScenario.launch(AppDetailActivity::class.java).use { scenario ->
      scenario.onActivity { host ->
        val tabs = TabLayout(host)
        val pager = ViewPager2(host)
        var navigation = DetailTabNavigation().locate(STATIC, "library")
        val controller = DetailTabController(host, pager, tabs, { _, type -> navigation = navigation.select(type) }, {})
        val spec = DetailTabSpec(listOf(DetailTabItem(NATIVE, "Native")))
        controller.setup("example", 1, spec)
        tabs.getTabAt(0)!!.select()
        navigation = navigation.resolve(listOf(NATIVE, STATIC), staticPending = false)
        controller.render(navigation.selectedType, true) { "Static" }
        assertEquals(NATIVE, navigation.selectedType)
        assertNull(navigation.pending)
        assertEquals(0, pager.currentItem)
        controller.reset()
      }
    }
  }
}
