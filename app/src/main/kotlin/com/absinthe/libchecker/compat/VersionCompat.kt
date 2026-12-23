package com.absinthe.libchecker.compat

import android.content.Context
import android.os.Build
import android.os.SystemProperties
import com.absinthe.libchecker.R
import com.absinthe.libchecker.app.SystemServices
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.dex.DexArchiveScanner
import com.absinthe.libchecker.utils.extensions.toClassDefType
import com.absinthe.libchecker.utils.showToast
import java.io.File

object VersionCompat {

  private const val CLASS_NAME_CLIPBOARD_OVERLAY_VIEW = "com.android.systemui.clipboardoverlay.ClipboardOverlayView"

  internal fun shouldForceClipboardToast(
    brand: String = Build.BRAND,
    readProperty: (String) -> String? = { runCatching { SystemProperties.get(it) }.getOrNull() }
  ): Boolean {
    if (readProperty("ro.oplus.image.system_ext.area") == "domestic") return true

    // MagicOS can retain the SystemUI overlay without displaying it (#2323).
    return brand.equals("HONOR", ignoreCase = true) &&
      readProperty("ro.hw.country").equals("cn", ignoreCase = true)
  }

  private val hasClipboardOverlayView: Boolean by lazy {
    if (shouldForceClipboardToast()) return@lazy false

    val systemUi = Constants.PackageNames.SYSTEMUI
    val pm = SystemServices.packageManager
    // Prefer the overlay layout even when SystemUI's DEX cannot be scanned.
    val hasLayout = runCatching {
      pm.getResourcesForApplication(systemUi).getIdentifier("clipboard_overlay", "layout", systemUi) != 0
    }.getOrDefault(false)
    hasLayout || runCatching {
      val sourceDir = pm.getApplicationInfo(systemUi, 0).sourceDir ?: return@runCatching false
      DexArchiveScanner.findDexClasses(
        File(sourceDir),
        listOf(CLASS_NAME_CLIPBOARD_OVERLAY_VIEW.toClassDefType())
      ).isNotEmpty()
    }.getOrDefault(false)
  }

  fun showCopiedOnClipboardToast(context: Context) {
    // See also: https://developer.android.com/about/versions/13/features/copy-paste
    if (!OsUtils.atLeastT() || !hasClipboardOverlayView) {
      context.showToast(R.string.toast_copied_to_clipboard)
    }
  }
}
