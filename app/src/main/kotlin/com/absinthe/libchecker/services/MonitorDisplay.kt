package com.absinthe.libchecker.services

import android.content.Context
import android.graphics.Path
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import androidx.annotation.RequiresApi
import androidx.core.graphics.PathParser
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.extensions.dp
import kotlin.math.abs

@RequiresApi(Build.VERSION_CODES.Q)
internal class MonitorDisplay(context: Context) {
  val renderer = BadgeRenderer(context)
  private val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
  private val metrics = context.resources.displayMetrics
  val width = (metrics.widthPixels * 0.9f).toInt()
  private val center = metrics.widthPixels / 2f
  private val cutout = display.cutout
  private val top = cutout?.boundingRectTop
  val anchor = runCatching {
    if (top == null || top.isEmpty || metrics.widthPixels > metrics.heightPixels) return@runCatching null
    val path = if (OsUtils.atLeastS()) cutout?.cutoutPath else null
    val outline = path?.let { Path(it) } ?: legacyOutline(context) ?: return@runCatching null
    if (!outline.op(Path().apply { addRect(RectF(top), Path.Direction.CW) }, Path.Op.INTERSECT)) return@runCatching null
    val bounds = RectF()
    outline.computeBounds(bounds, true)
    bounds.takeIf {
      abs(it.centerX() - center) <= 4.dp && it.width() in 6.dp.toFloat()..(metrics.widthPixels * 0.6f) &&
        it.height() in 5.dp.toFloat()..64.dp.toFloat() && it.bottom <= 96.dp
    }
  }.getOrNull() ?: RectF(center, 0f, center, 0f)

  val cardTop = maxOf(cutout?.safeInsetTop ?: 0, anchor.bottom.toInt(), 32.dp) + 6.dp

  val extraRows = if (OsUtils.atLeastR()) {
    ((metrics.heightPixels - cardTop - 126.dp - ComponentBadge.BUTTON_SPACE) / 48.dp).coerceIn(1, 5)
  } else {
    0
  }

  @Suppress("DiscouragedApi")
  private fun legacyOutline(context: Context): Path? {
    if (display.rotation != 0) return null
    val id = context.resources.getIdentifier("config_mainBuiltInDisplayCutout", "string", "android")
    if (id == 0) return null
    val spec = context.getString(id).substringBefore("@bottom").trim()
    val offset = when {
      "@left" in spec -> 0f
      "@right" in spec -> metrics.widthPixels.toFloat()
      else -> center
    }
    return PathParser.createPathFromPathData(spec.substringBefore('@').trim()).apply {
      if ("@dp" in spec) transform(android.graphics.Matrix().apply { setScale(metrics.density, metrics.density) })
      offset(offset, 0f)
    }
  }
}
