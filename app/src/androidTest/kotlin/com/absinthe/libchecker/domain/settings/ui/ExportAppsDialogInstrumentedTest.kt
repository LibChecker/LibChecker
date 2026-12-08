package com.absinthe.libchecker.domain.settings.ui

import android.widget.Button
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.settings.model.ExportAppsDialogState as State
import com.google.android.material.progressindicator.LinearProgressIndicator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportAppsDialogInstrumentedTest {
  @Test
  fun progressSurvivesCancellationAndRetry() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    instrumentation.runOnMainSync {
      val view = ExportAppsDialogView(ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme))
      val indicator = view.children.filterIsInstance<LinearProgressIndicator>().single()
      view.bind(State.Exporting(0)) {}
      assertTrue(indicator.isVisible && indicator.isIndeterminate)

      view.bind(State.Cancelling) {}
      view.bind(State.Incomplete(null, empty = false)) {}
      assertFalse(indicator.isVisible)

      view.bind(State.Exporting(0)) {}
      view.bind(State.Exporting(42)) {}
      assertTrue(indicator.isVisible)
      assertFalse(indicator.isIndeterminate)
      assertEquals(42, indicator.progress)

      view.bind(State.Exporting(95)) {}
      val button = view.children.filterIsInstance<Button>().single { it.text == view.context.getString(android.R.string.cancel) }
      assertTrue(button.isEnabled)
      view.bind(State.Exporting(95, canCancel = false)) {}
      assertFalse(button.isEnabled)
    }
  }
}
