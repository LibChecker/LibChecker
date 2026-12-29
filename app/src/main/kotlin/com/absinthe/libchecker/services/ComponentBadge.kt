package com.absinthe.libchecker.services

import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Picture
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.text.TextUtils
import android.util.LruCache
import android.util.TypedValue
import androidx.core.graphics.createBitmap
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.data.monitor.NativeLoad
import com.absinthe.libchecker.domain.rules.RuleInfo
import com.absinthe.libchecker.domain.rules.iconRes
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.extensions.dp
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class ComponentBadge(
  val component: ComponentName,
  val rule: RuleInfo,
  val type: Int,
  val userId: Int,
  val others: List<RuleInfo> = emptyList(),
  val privateCopy: Boolean = false,
  val durationNs: Long? = null,
  val earlierLoads: List<NativeLoad> = emptyList()
) {
  val expandable get() = OsUtils.atLeastR() && others.isNotEmpty() && earlierLoads.size == others.size

  val footerHeight get() = if (expandable) BUTTON_SPACE else 0

  fun changesFrom(old: ComponentBadge): Int {
    if (old.component.packageName != component.packageName || old.userId != userId) return APP
    var changes = 0
    if ((old.type == NATIVE) != (type == NATIVE) || old.others != others) changes = HEADER
    if (old.type != type || old.rule.label != rule.label || old.rule.iconRes != rule.iconRes) changes = changes or RULE
    if (old.component != component || old.privateCopy != privateCopy || old.durationNs != durationNs) changes = changes or SUBTITLE
    return changes
  }

  companion object {
    val BUTTON_SPACE get() = 36.dp
    const val APP = 1
    const val HEADER = 2
    const val RULE = 4
    const val SUBTITLE = 8
  }
}

internal fun formatLoadTime(ns: Long): String = when {
  ns < 1_000 -> "<1 μs"
  ns < 999_500 -> "${(ns + 500) / 1_000} μs"
  ns < 99_950_000 -> String.format(Locale.ROOT, "%.1f ms", ns / 1e6)
  ns < 999_500_000 -> "${(ns + 500_000) / 1_000_000} ms"
  else -> String.format(Locale.ROOT, "%.2f s", ns / 1e9)
}

// A visible card often changes rule several times. Keep mutable drawing state serial
// and scoped to that card, so density, theme and language changes get fresh assets.
internal class BadgeRenderer(private val context: Context) {
  private val worker = Dispatchers.IO.limitedParallelism(1)

  // VectorDrawable can reuse a larger raster when its bounds shrink. Keep sizes separate.
  private data class IconKey(val res: Int, val tint: Boolean, val small: Boolean)
  private val icons = LruCache<IconKey, Drawable>(10)
  private class Header(val app: ApplicationInfo, val title: String, val icon: Drawable)
  private var header: Header? = null
  private val fontScale = context.resources.configuration.fontScale.coerceIn(0.85f, 1.35f)
  private val medium by lazy { Typeface.create("sans-serif-medium", Typeface.NORMAL) }
  private fun font(size: Int, tint: Int, face: Typeface = medium) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
    color = tint
    textSize = size.dp * fontScale
    typeface = face
  }

  private val primary by lazy { font(14, Color.WHITE) }
  private val statusPaint by lazy { font(12, 0xffb5b5bc.toInt(), Typeface.DEFAULT) }
  private val secondary by lazy { font(13, 0xffdedee6.toInt()) }
  private val subtitle by lazy { font(11, 0xffaeafb9.toInt(), Typeface.DEFAULT) }
  private val timing by lazy { font(11, 0xffc4c4cc.toInt()).apply { fontFeatureSettings = "tnum" } }
  private val tag by lazy { font(10, 0xffe4e4eb.toInt()) }
  private val divider by lazy {
    Paint().apply {
      color = 0x38ffffff
      strokeWidth = (context.resources.displayMetrics.density * 0.5f).coerceAtLeast(1f)
    }
  }
  private val tagFill by lazy { Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xff29292e.toInt() } }

  // MagicOS may replace a shell caller's launcher icon with a one-pixel color swatch.
  private fun ApplicationInfo.badgeIcon(pm: PackageManager): Drawable {
    val normal = loadIcon(pm)
    if (icon == 0 || normal !is BitmapDrawable || normal.bitmap.width != 1 || normal.bitmap.height != 1) return normal
    return runCatching {
      val resources = pm.getResourcesForApplication(this)
      val value = TypedValue()
      resources.getValue(icon, value, true)
      if (value.string?.endsWith(".xml") == true) {
        resources.getXml(icon).use { Drawable.createFromXml(resources, it) }
      } else {
        resources.openRawResource(icon).use { Drawable.createFromResourceStream(resources, value, it, null) }
      }
    }.getOrNull() ?: normal
  }

  private fun icon(rule: RuleInfo, small: Boolean = false): Drawable? {
    val key = IconKey(rule.iconRes, rule.isSimpleColorIcon, small)
    icons.get(key)?.let { return it }
    val drawable = rule.iconRes.takeIf { it > 0 }?.let { context.getDrawable(it)?.mutate() }
    val result = drawable ?: context.getDrawable(R.drawable.ic_component_monitor)?.mutate() ?: return null
    if (drawable == null || rule.isSimpleColorIcon) result.setTint(Color.WHITE)
    icons.put(key, result)
    return result
  }

  suspend fun render(badge: ComponentBadge, maxWidth: Int): Bitmap = withContext(worker) {
    val (component, rule, type, userId, others, privateCopy) = badge
    val pm = context.packageManager
    val app = if (userId == android.os.Process.myUid() / 100000) {
      runCatching { pm.getApplicationInfo(component.packageName, 0) }.getOrNull()
    } else {
      null
    }
    ensureActive()
    // Reuse only while PackageManager still returns the same application object.
    val identity = app?.let {
      header?.takeIf { it.app === app } ?: Header(app, app.loadLabel(pm).toString().replace('\n', ' '), app.badgeIcon(pm))
        .also { header = it }
    }
    val title = identity?.title ?: component.packageName
    val appIcon = identity?.icon ?: pm.defaultActivityIcon
    ensureActive()
    val subtitleText = if (privateCopy) "…/${component.className}" else component.className
    val kind = context.getString(
      when (type) {
        NATIVE -> R.string.ref_category_native
        ACTIVITY -> R.string.ref_category_activity
        RECEIVER -> R.string.ref_category_br
        PROVIDER -> R.string.ref_category_cp
        else -> R.string.ref_category_service
      }
    )
    val status = context.getString(if (type == NATIVE) R.string.component_monitor_loading else R.string.component_monitor_starting)
    val statusWidth = statusPaint.measureText(status)
    val gap = 6.dp
    val start = 54.dp.toFloat()
    val end = 18.dp
    val kindWidth = tag.measureText(kind)
    val tagWidth = minOf(kindWidth + 16.dp, (maxWidth - start - end) * 0.6f)
    val count = minOf(4, others.size)
    val more = if (others.size > count) "+${others.size - count}" else ""
    val moreWidth = tag.measureText(more)
    val cluster = if (others.isEmpty()) 0f else count * 18.dp + moreWidth + 8.dp
    val titleWidth = primary.measureText(title)
    val ruleWidth = secondary.measureText(rule.label)
    val subtitleWidth = subtitle.measureText(subtitleText)
    val needed = maxOf(
      titleWidth + gap + statusWidth + cluster + 1.dp,
      ruleWidth + 12.dp + tagWidth,
      subtitleWidth + 2.dp
    )
    val width = (start + needed + end).toInt().coerceAtLeast(if (badge.expandable) 280.dp else 214.dp).coerceAtMost(maxWidth)
    ensureActive()
    val bitmap = createBitmap(width, 94.dp)
    val canvas = Canvas(bitmap)
    fun drawIcon(drawable: Drawable, y: Int, radius: Int) {
      val x = 30.dp
      drawable.setBounds(x - radius, y - radius, x + radius, y + radius)
      drawable.draw(canvas)
    }
    drawIcon(appIcon, 23.dp, 12.dp)
    icon(rule)?.let { drawIcon(it, 55.dp, 10.dp) }
    val headerSpace = width - start - end - gap - statusWidth
    val titleSpace = if (count > 0 && headerSpace > cluster + 36.dp) {
      var x = width - end - cluster + 8.dp
      for (i in 0 until count) {
        val drawable = icon(others[i], small = true)
        drawable?.setBounds(x.toInt(), 16.dp, x.toInt() + 14.dp, 30.dp)
        drawable?.draw(canvas)
        x += 18.dp
      }
      if (more.isNotEmpty()) line(canvas, more, tag, x, 23.dp, width - x, moreWidth)
      headerSpace - cluster
    } else {
      headerSpace.coerceAtLeast(0f)
    }
    val name = if (titleWidth <= titleSpace) title else TextUtils.ellipsize(title, primary, titleSpace, TextUtils.TruncateAt.END).toString()
    val baseline = 23.dp - (primary.ascent() + primary.descent()) / 2
    canvas.drawText(name, start, baseline, primary)
    val nameWidth = if (name === title) titleWidth else primary.measureText(name)
    canvas.drawText(status, start + nameWidth + gap, baseline, statusPaint)
    canvas.drawLine(end.toFloat(), 39.dp.toFloat(), (width - end).toFloat(), 39.dp.toFloat(), divider)
    drawRowText(canvas, width - end, rule, subtitleText, kind, type == NATIVE, badge.durationNs)
    bitmap
  }

  suspend fun details(badge: ComponentBadge, width: Int, measured: (NativeLoad) -> Long?): List<Picture> = withContext(worker) {
    val kind = context.getString(R.string.ref_category_native)
    badge.earlierLoads.mapIndexed { index, load ->
      ensureActive()
      val rule = badge.others[index]
      // Record commands instead of retaining a full-width bitmap for every library.
      val picture = Picture()
      val canvas = picture.beginRecording(width, 48.dp)
      canvas.translate(0f, -39.dp.toFloat())
      icon(rule)?.let {
        it.setBounds(20.dp, 45.dp, 40.dp, 65.dp)
        it.draw(canvas)
      }
      val name = if (load.privateCopy) "…/${load.name}" else load.name
      drawRowText(canvas, width - 18.dp, rule, name, kind, true, measured(load))
      picture.endRecording()
      picture
    }
  }

  private fun line(canvas: Canvas, value: String, paint: TextPaint, x: Float, y: Int, available: Float, measured: Float, truncate: TextUtils.TruncateAt = TextUtils.TruncateAt.END) {
    val text = if (measured <= available) value else TextUtils.ellipsize(value, paint, available.coerceAtLeast(0f), truncate)
    canvas.drawText(text.toString(), x, y - (paint.ascent() + paint.descent()) / 2, paint)
  }

  private fun drawRowText(canvas: Canvas, right: Int, rule: RuleInfo, subtitleText: String, kind: String, native: Boolean, duration: Long?) {
    val start = 54.dp.toFloat()
    val kindWidth = tag.measureText(kind)
    val tagWidth = minOf(kindWidth + 16.dp, (right - start) * 0.6f)
    val ruleWidth = secondary.measureText(rule.label)
    val subtitleWidth = subtitle.measureText(subtitleText)
    val tagX = right - tagWidth
    line(canvas, rule.label, secondary, start, 55.dp, tagX - start - 10.dp, ruleWidth)
    canvas.drawRoundRect(tagX, 45.dp.toFloat(), right.toFloat(), 65.dp.toFloat(), 10.dp.toFloat(), 10.dp.toFloat(), tagFill)
    line(canvas, kind, tag, tagX + 8.dp, 55.dp, tagWidth - 16.dp, kindWidth)
    var available = right - start
    if (native && duration != null && duration > 0) {
      val text = formatLoadTime(duration)
      val unit = text.indexOf(' ')
      val size = timing.measureText(text)
      val x = tagX + (tagWidth - size) / 2f
      if (x - start >= 10.dp + subtitle.measureText("….so") && x + size <= right + 8.dp) {
        val y = 76.dp - (timing.ascent() + timing.descent()) / 2
        timing.color = 0xffc4c4cc.toInt()
        canvas.drawText(text, 0, unit, x, y, timing)
        timing.color = 0xff92929a.toInt()
        canvas.drawText(text, unit, text.length, x + timing.measureText(text, 0, unit), y, timing)
        available = x - start - 10.dp
      }
    }
    line(canvas, subtitleText, subtitle, start, 76.dp, available, subtitleWidth, TextUtils.TruncateAt.START)
  }
}
