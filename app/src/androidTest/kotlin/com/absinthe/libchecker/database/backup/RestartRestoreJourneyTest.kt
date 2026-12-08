package com.absinthe.libchecker.database.backup

import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.RestartRestoreActivity
import com.absinthe.libchecker.database.LCDatabase
import com.absinthe.libchecker.database.entity.TimeStampItem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

// The host runs each half separately because ProcessPhoenix terminates instrumentation.
class RestartRestoreJourneyTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val restored = TimeStampItem(20, null, "after restart")

  @Test
  fun prepareFreshEmulator() {
    assumeTrue(InstrumentationRegistry.getArguments().getString("freshEmulatorRestore") == "true")
    check(Build.HARDWARE.startsWith("ranchu") || Build.HARDWARE.startsWith("goldfish"))
    runBlocking {
      val live = LCDatabase.getDatabase().lcDao()
      check(live.getTimeStamps().isEmpty())
      live.insert(TimeStampItem(10, null, "before restart"))
      val source = LCDatabase.openDatabase("restart-source")
      try {
        source.lcDao().insert(restored)
      } finally {
        source.close()
      }
    }
    context.packageManager.setComponentEnabledSetting(
      ComponentName(context, RestartRestoreActivity::class.java),
      PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
      PackageManager.DONT_KILL_APP
    )
  }

  @Test
  fun verifyAfterRestart() {
    assumeTrue(InstrumentationRegistry.getArguments().getString("freshEmulatorRestore") == "true")
    runBlocking {
      assertEquals(listOf(restored), LCDatabase.getDatabase().lcDao().getTimeStamps())
    }
  }
}
