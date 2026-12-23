package com.absinthe.libchecker.ui.preference.view

import android.content.Context
import android.view.InflateException
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.appcompat.view.ContextThemeWrapper
import androidx.appcompat.widget.SwitchCompat
import androidx.preference.PreferenceViewHolder
import androidx.preference.SwitchPreferenceCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.R
import com.absinthe.libchecker.view.app.createCompatibleSwitch
import com.google.android.material.materialswitch.MaterialSwitch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PreferenceSwitchInstrumentedTest {
  private val brokenMaterial: (Context) -> MaterialSwitch = {
    throw InflateException("AnimatedVectorDrawable", ClassCastException("AdaptiveIconDrawable cannot be cast to VectorDrawable"))
  }

  @Test
  fun fallbackFollowsPreferenceClicksAndRebinding() = withTheme { context ->
    val row = LayoutInflater.from(context).inflate(R.layout.preference_m3e, FrameLayout(context), false)
    val frame = row.findViewById<ViewGroup>(android.R.id.widget_frame)
    frame.addView(PreferenceSwitchView(context, null, brokenMaterial))
    val widget = row.findViewById<SwitchCompat>(androidx.preference.R.id.switchWidget)
    assertEquals(SwitchCompat::class.java, widget.javaClass)
    assertFalse(widget.isClickable)
    assertFalse(widget.isFocusable)
    val holder = PreferenceViewHolder.createInstanceForTests(row)
    val preference = SwitchPreferenceCompat(context).apply {
      isPersistent = false
      isChecked = true
    }
    preference.onBindViewHolder(holder)
    assertTrue(widget.isChecked)
    assertTrue(row.performClick())
    assertFalse(preference.isChecked)
    preference.onBindViewHolder(holder)
    assertFalse(widget.isChecked)
    assertTrue(row.performClick())
    assertTrue(preference.isChecked)
  }

  @Test
  fun standaloneFallbackDispatchesCheckedChanges() = withTheme { context ->
    val widget = createCompatibleSwitch(context, brokenMaterial)
    assertEquals(SwitchCompat::class.java, widget.javaClass)
    val changes = mutableListOf<Boolean>()
    widget.setOnCheckedChangeListener { _, checked -> changes.add(checked) }
    widget.performClick()
    widget.performClick()
    assertEquals(listOf(true, false), changes)
  }

  @Test
  fun healthyThemeInflatesMaterialPreference() = withTheme { context ->
    val view = LayoutInflater.from(context).inflate(R.layout.preference_widget_material_switch, FrameLayout(context), false)
    assertTrue(view.findViewById<SwitchCompat>(androidx.preference.R.id.switchWidget) is MaterialSwitch)
  }

  private fun withTheme(block: (Context) -> Unit) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    instrumentation.runOnMainSync {
      val context = ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme).apply {
        theme.applyStyle(R.style.ThemeOverlay, true)
      }
      block(context)
    }
  }
}
