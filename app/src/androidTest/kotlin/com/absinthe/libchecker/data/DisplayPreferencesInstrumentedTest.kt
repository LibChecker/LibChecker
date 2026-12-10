package com.absinthe.libchecker.data

import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.constant.options.AdvancedOptions
import com.absinthe.libchecker.data.app.GlobalAppListSettingsRepository
import com.absinthe.libchecker.data.settings.GlobalAppearanceSettingsRepository
import com.absinthe.libchecker.data.statistics.GlobalLibReferenceSettingsRepository
import com.absinthe.libchecker.utils.SPUtils
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DisplayPreferencesInstrumentedTest {
  @Test fun repositoryAndWidgetWritesReachActiveCollectorsAndLateReaders() = runBlocking {
    val appearance = GlobalAppearanceSettingsRepository()
    val apps = GlobalAppListSettingsRepository(appearance)
    val references = GlobalLibReferenceSettingsRepository(appearance)
    val keys = listOf(
      Constants.PREF_ADVANCED_OPTIONS,
      Constants.PREF_ITEM_ADVANCED_OPTIONS,
      Constants.PREF_COLORFUL_ICON,
      Constants.PREF_LIB_REF_THRESHOLD
    )
    val saved = SPUtils.sp.all
    try {
      val options = apps.displayOptions xor AdvancedOptions.SHOW_SYSTEM_APPS
      assertChange(references.showSystemAppsValues, !references.showSystemApps) {
        apps.setDisplayOptions(options)
      }
      assertEquals(options, apps.displayOptionsValues.first())

      val itemOptions = apps.itemDisplayOptions xor AdvancedOptions.MARK_DISABLED
      assertChange(apps.itemDisplayOptionsValues, itemOptions) { apps.setItemDisplayOptions(itemOptions) }

      val threshold = if (references.threshold == 2) 3 else 2
      assertChange(references.thresholdValues, threshold) { references.setThreshold(threshold) }

      val colorful = !apps.colorfulRuleIcon
      assertChange(references.colorfulRuleIconValues, colorful) {
        SPUtils.sp.edit { putBoolean(Constants.PREF_COLORFUL_ICON, colorful) }
      }
      assertEquals(colorful, apps.colorfulRuleIcon)
    } finally {
      SPUtils.sp.edit {
        keys.forEach { key ->
          when (val value = saved[key]) {
            is Int -> putInt(key, value)
            is Boolean -> putBoolean(key, value)
            null -> remove(key)
            else -> error("Unexpected preference type for $key")
          }
        }
      }
    }
  }

  private suspend fun <T> assertChange(values: Flow<T>, expected: T, write: suspend () -> Unit) {
    withTimeout(5000) {
      values.onEach { if (it != expected) write() }.first { it == expected }
      assertEquals(expected, values.first())
    }
  }
}
