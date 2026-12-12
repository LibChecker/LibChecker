package com.absinthe.libchecker.data.rules

import android.content.pm.PackageInfo
import android.view.ContextThemeWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.database.RulesRepository
import com.absinthe.libchecker.domain.app.detail.model.LibStringItem
import com.absinthe.libchecker.domain.app.detail.model.LibraryDetailBottomSheetState
import com.absinthe.libchecker.domain.app.detail.model.LibraryDetailContentDisplay
import com.absinthe.libchecker.domain.app.detail.model.LibraryDetailHeaderDisplay
import com.absinthe.libchecker.domain.app.detail.model.LibraryDetailLocaleDisplay
import com.absinthe.libchecker.domain.app.detail.presentation.DetailAnalysisTarget
import com.absinthe.libchecker.domain.app.detail.presentation.DetailPackageState
import com.absinthe.libchecker.domain.app.detail.presentation.content.DetailContentLoader
import com.absinthe.libchecker.domain.app.detail.ui.view.LibDetailBottomSheetView
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import com.absinthe.libchecker.utils.SPUtils
import com.google.android.material.tabs.TabLayout
import java.util.Locale
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class RuleLanguageInstrumentedTest {
  private val ruleSettings: RuleSettingsRepository get() = GlobalContext.get().get()

  @Test fun bindingFallbackDoesNotSaveLanguageButUserSelectionDoes() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    instrumentation.runOnMainSync {
      val choices = mutableListOf<String>()
      val view = LibDetailBottomSheetView(ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme), onLocaleSelected = choices::add)
      view.bind(
        LibraryDetailBottomSheetState.Content(
          "test",
          LibraryDetailHeaderDisplay(com.absinthe.lc.rulesbundle.R.drawable.ic_sdk_placeholder, true),
          LibraryDetailContentDisplay(
            listOf(
              LibraryDetailLocaleDisplay("zh-Hans", "中文", emptyList()),
              LibraryDetailLocaleDisplay("en", "English", emptyList())
            ),
            "zh-Hans"
          )
        )
      )
      assertEquals(emptyList<String>(), choices)
      // RecyclerView has not attached its header in this isolated view test.
      val tabs = LibDetailBottomSheetView::class.java.getDeclaredField("tabLayout").let {
        it.isAccessible = true
        it.get(view) as TabLayout
      }
      tabs.selectTab(tabs.getTabAt(1))
      tabs.selectTab(tabs.getTabAt(0))
      tabs.selectTab(tabs.getTabAt(0))
      assertEquals(listOf("en", "zh-Hans", "zh-Hans"), choices)
    }
  }

  @Test fun defaultsToDeviceLanguageAndRefreshesExistingLabelsAndNativeCache() = runBlocking {
    val saved = SPUtils.sp.getString(Constants.PREF_RULE_LANGUAGE, null)
    val systemLocale = Locale.getDefault()
    try {
      SPUtils.sp.edit().remove(Constants.PREF_RULE_LANGUAGE).commit()
      Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
      assertEquals("zh-Hans", ruleSettings.preferredRuleLanguage)
      assertEquals("信鸽推送", RulesRepository.getRule("libxguardian.so", NATIVE, true)!!.label)
      assertNull(SPUtils.sp.getString(Constants.PREF_RULE_LANGUAGE, null))
      Locale.setDefault(Locale.US)
      assertEquals("en", ruleSettings.preferredRuleLanguage)
      val loader = GlobalContext.get().get<DetailContentLoader>()
      val state = loader.contentState
      val preview = DetailPackageState(DetailAnalysisTarget.Preview("test")).apply {
        packageInfo = PackageInfo().apply { packageName = "example" }
      }
      state.emitNativeLibTabs(mapOf("arm64-v8a" to listOf(LibStringItem("libxguardian.so"))))
      coroutineScope { loader.loadSoAnalysisData(this, preview, "arm64-v8a") }
      val items = requireNotNull(state.nativeLibItems.value)
      assertEquals("Xinge Push", items.single().rule!!.label)
      Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
      for ((language, label) in listOf("zh-Hans" to "信鸽推送", "ja" to "Xinge Push", "zh_Hant" to "信鸽推送", "en" to "Xinge Push")) {
        ruleSettings.preferredRuleLanguage = language
        state.cacheNativeLibItems("x86", true, items)
        coroutineScope { loader.refreshRules(this) }
        assertEquals(language, SPUtils.sp.getString(Constants.PREF_RULE_LANGUAGE, null))
        assertEquals(label, state.nativeLibItems.value!!.single().rule!!.label)
        assertEquals(label, RulesRepository.getRule("libxguardian.so", NATIVE, true)!!.label)
        assertNull(state.cachedNativeLibItems("x86", true))
      }
    } finally {
      Locale.setDefault(systemLocale)
      ruleSettings.preferredRuleLanguage = saved.orEmpty()
      if (saved == null) SPUtils.sp.edit().remove(Constants.PREF_RULE_LANGUAGE).commit()
    }
  }
}
