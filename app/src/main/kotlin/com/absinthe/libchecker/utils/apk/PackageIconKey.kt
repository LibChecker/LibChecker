package com.absinthe.libchecker.utils.apk

import android.content.Context
import android.content.pm.PackageInfo
import android.content.res.Configuration
import com.absinthe.libchecker.R
import me.zhanghai.android.appiconloader.AppIconLoader

/** Identifies the installed package revision, Android user, raster dimensions and night resources. */
data class PackageIconKey(private val packageRevision: String, private val sizePx: Int, private val nightMode: Int = Configuration.UI_MODE_NIGHT_NO) {
  val value = "$packageRevision:$sizePx:$nightMode"

  @Volatile
  private var lastOverride: DisplayKey? = null

  fun forDisplay(context: Context, sizePx: Int): String {
    val night = nightMode(context)
    if (sizePx == this.sizePx && night == nightMode) return value
    val previous = lastOverride
    if (previous != null && previous.sizePx == sizePx && previous.night == night) return previous.key
    val key = "$packageRevision:$sizePx:$night"
    lastOverride = DisplayKey(sizePx, night, key)
    return key
  }

  private class DisplayKey(val sizePx: Int, val night: Int, val key: String)

  companion object {
    fun create(info: PackageInfo, context: Context): PackageIconKey? {
      if (info.applicationInfo == null) return null
      val revision = "${AppIconLoader.getIconKey(info, context)}:${info.lastUpdateTime}"
      return PackageIconKey(revision, context.resources.getDimensionPixelSize(R.dimen.app_icon_size), nightMode(context))
    }

    private fun nightMode(context: Context): Int = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
  }
}
