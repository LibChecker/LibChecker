package com.absinthe.libchecker.utils.timber

import android.util.Log
import com.absinthe.libchecker.utils.Telemetry
import timber.log.Timber

class ReleaseTree(private val debugMode: () -> Boolean) : Timber.DebugTree() {

  override fun isLoggable(tag: String?, priority: Int): Boolean {
    return (
      !(priority == Log.VERBOSE || priority == Log.DEBUG || priority == Log.INFO) ||
        debugMode()
      )
  }

  override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
    if (!isLoggable(tag, priority)) {
      return
    }
    super.log(priority, "<LC_REL>$tag", message, t)

    t?.let {
      if (priority == Log.ERROR) {
        val stack = Log.getStackTraceString(it)
        if (stack.contains("was cancelled") ||
          stack.contains("NameNotFoundException") ||
          stack.contains("DeadSystemException")
        ) {
          return
        }
        Telemetry.recordException(it)
      }
    }
  }
}
