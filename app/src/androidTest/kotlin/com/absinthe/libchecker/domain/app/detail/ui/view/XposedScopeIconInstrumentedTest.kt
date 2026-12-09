package com.absinthe.libchecker.domain.app.detail.ui.view

import android.os.SystemClock
import android.widget.ImageView
import androidx.core.view.descendants
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.app.detail.model.XposedInfoItemDisplay
import com.absinthe.libchecker.domain.app.detail.model.XposedScopeAppDisplay
import com.absinthe.libchecker.domain.snapshot.track.ui.TrackActivity
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class XposedScopeIconInstrumentedTest {
  @Test
  fun bindsInstalledAndMissingScopeAppsTogether() {
    ActivityScenario.launch(TrackActivity::class.java).use { scenario ->
      lateinit var icons: List<ImageView>
      scenario.onActivity { activity ->
        val name = activity.packageName
        val installed = activity.packageManager.getPackageInfo(name, 0)
        val apps = listOf(
          XposedScopeAppDisplay(name, name, installed),
          XposedScopeAppDisplay("missing", "missing", null)
        )
        val row = XposedInfoBottomSheetView.XposedDetailItemView(activity)
        activity.setContentView(row)
        row.bind(XposedInfoItemDisplay.ScopeApps(R.drawable.ic_settings, "Scope", apps))

        icons = apps.map { app ->
          row.descendants.filterIsInstance<ImageView>().single {
            it.contentDescription == app.packageName
          }
        }
      }

      val deadline = SystemClock.uptimeMillis() + 5000
      var ready = false
      while (!ready && SystemClock.uptimeMillis() < deadline) {
        scenario.onActivity { ready = icons.all { it.drawable != null } }
        if (!ready) SystemClock.sleep(16)
      }
      assertTrue("Both scope icons should have a drawable", ready)
    }
  }
}
