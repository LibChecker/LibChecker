package com.absinthe.libchecker.utils

import android.content.pm.ApplicationInfo
import android.content.pm.ApplicationInfoHidden
import dev.rikka.tools.refine.Refine

/**
 * Refer to com.catchingnow.icebox.sdk_client
 */
object FreezeUtils {
  private const val FLAG_HIDDEN = 1 shl 27

  private fun isAppHidden(ai: ApplicationInfo): Boolean {
    return runCatching {
      val flags: Int = Refine.unsafeCast<ApplicationInfoHidden>(ai).privateFlags
      flags or ApplicationInfoHidden.PRIVATE_FLAG_HIDDEN == flags
    }.getOrElse { failure ->
      ai.flags or FLAG_HIDDEN == ai.flags
    }
  }

  fun isAppFrozen(applicationInfo: ApplicationInfo): Boolean {
    return isAppHidden(applicationInfo) || !applicationInfo.enabled
  }
}
