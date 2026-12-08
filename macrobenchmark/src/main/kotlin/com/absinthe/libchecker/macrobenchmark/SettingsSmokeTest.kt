package com.absinthe.libchecker.macrobenchmark

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.util.regex.Pattern
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsSmokeTest {
  private val target = InstrumentationRegistry.getArguments().getString("settingsTarget", "com.absinthe.libchecker.debug")
  private val launch = "am start -W -a android.intent.action.APPLICATION_PREFERENCES " +
    "-n $target/com.absinthe.libchecker.domain.home.ui.MainActivity"

  init {
    require(target == "com.absinthe.libchecker.debug" || target == "com.absinthe.libchecker")
  }

  @Test
  fun colorfulIconSurvivesProcessRestart() {
    val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    // Release packaging shortens resource names. Match the visible labels on the English and Chinese test devices.
    val appearance = By.pkg(target).desc(Pattern.compile("(Appearance|界面),.*", Pattern.DOTALL))
    val title = "(Colorful icon|多彩图标),.*"
    val row = By.pkg(target).desc(Pattern.compile(title, Pattern.DOTALL))
    val enabled = "(On|开启)"
    val disabled = "(Off|关闭)"

    fun reopen() {
      device.executeShellCommand("am force-stop $target")
      device.executeShellCommand(launch)
      requireNotNull(device.wait(Until.findObject(appearance), 15_000)).click()
      check(device.wait(Until.hasObject(row), 10_000))
    }

    fun checked(): Boolean {
      val description = device.findObject(row).contentDescription
      val state = description.substringAfterLast(", ")
      check(state.matches(Regex(enabled)) || state.matches(Regex(disabled))) { description }
      return state.matches(Regex(enabled))
    }

    fun changeTo(value: Boolean) {
      val state = if (value) enabled else disabled
      val expected = Pattern.compile(title + state, Pattern.DOTALL)
      device.findObject(row).click()
      check(device.wait(Until.hasObject(By.pkg(target).desc(expected)), 5_000))
      device.pressHome()
      device.waitForIdle()
    }

    reopen()
    val original = checked()
    try {
      changeTo(!original)
      reopen()
      assertEquals(!original, checked())
    } finally {
      reopen()
      if (checked() != original) changeTo(original)
      reopen()
      assertEquals(original, checked())
    }
  }

  @Test
  fun minifiedSettingsInflateAndResume() {
    val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    device.executeShellCommand("am force-stop $target")
    repeat(2) {
      device.executeShellCommand(launch)
      assertTrue(
        "Minified settings did not display preference rows",
        device.wait(
          Until.hasObject(
            By.res("android", "list")
              .pkg(target)
              .hasDescendant(By.clickable(true).desc(Pattern.compile(".+", Pattern.DOTALL)))
          ),
          10_000L
        )
      )
      device.pressHome()
      device.waitForIdle()
    }
  }
}
