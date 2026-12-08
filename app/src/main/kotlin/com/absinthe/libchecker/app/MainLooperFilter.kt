package com.absinthe.libchecker.app

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.absinthe.libchecker.LibCheckerApp
import com.absinthe.libchecker.database.RulesRepository
import com.absinthe.libchecker.utils.showToast
import com.google.android.gms.common.internal.BaseGmsClient
import timber.log.Timber

object MainLooperFilter {

  private val handler = Handler(Looper.getMainLooper())

  fun start() {
    handler.post {
      while (true) {
        runCatching {
          Looper.loop()
        }.getOrElse { e ->
          dealStackTraceException(e)
        }
      }
    }
  }

  private val heroes = setOf(
    "android.view.inputmethod.InputMethodManager.startInputInner",
    "android.window.BackMotionEvent.getTouchX()",
    "com.android.server.wm.ConfigurationContainer.setActivityType",
    "com.swift.sandhook",
    "handleTopResumedActivityChanged",
    "lspatch",
    "MultiSelectPopupWindow.showMultiSelectPopupWindow",
    "Service.startForeground()",
    "tryGetViewHolderForPositionByDeadline",
    "trying to unhide a view that was not hidden",
    "updateForceDarkMode",
    "Called attach on a child which is not detached",
    "Expected the adapter to be 'fresh' while restoring state",
    "Fragment no longer exists for key",
    "The specified child already has a parent",
    "Tmp detached view should be removed from RecyclerView",
    BaseGmsClient::class.java.name
  )

  @Throws(Throwable::class)
  private fun dealStackTraceException(e: Throwable) {
    val stack = Log.getStackTraceString(e)

    if (heroes.any { stack.contains(it) }) {
      Timber.w(e)
    } else if (stack.contains("ClipboardService")) {
      Timber.w(e)
      LibCheckerApp.app.showToast("Cannot access to ClipboardService")
    } else if (stack.contains("de.robv.android.xposed")) {
      Timber.w(e)
      LibCheckerApp.app.showToast("Encounter Xposed module crash")
    } else if (RulesRepository.isMissingRulesTableStack(stack)) {
      Timber.w(e)
      RulesRepository.deleteDatabase()
      RulesRepository.reinitialize()
    } else {
      throw e
    }
  }
}
