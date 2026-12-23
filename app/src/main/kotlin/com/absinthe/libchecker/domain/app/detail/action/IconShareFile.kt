package com.absinthe.libchecker.domain.app.detail.action

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.net.Uri
import android.os.Build
import android.util.DisplayMetrics
import android.util.TypedValue
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.toBitmap
import com.absinthe.libchecker.utils.copyToDocument
import com.absinthe.libchecker.utils.withDocumentExportIo
import java.io.IOException
import java.io.InputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import timber.log.Timber

internal data class IconSource(val packageName: String, val app: ApplicationInfo?, val layer: String? = null)

private const val MAX_EDGE = 1024
private const val VECTOR_EDGE = 512
private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"

internal suspend fun prepareIconShare(context: Context, icon: Drawable, source: IconSource): Uri = withContext(Dispatchers.IO) {
  val bitmap = source.readOriginal(context, icon)
  ensureActive()
  val name = source.packageName.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(230) + (source.layer?.let { "_$it" } ?: "")
  val file = PackageShareCache.publish(context.cacheDir, "$name.png") { temporary ->
    temporary.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    ensureActive()
  }
  FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
}

internal data class IconSize(val width: Int, val height: Int) {
  init {
    require(width > 0 && height > 0)
  }

  val edge get() = maxOf(width, height)

  fun fit(limit: Int): IconSize {
    if (edge <= limit) return this
    val scale = limit.toDouble() / edge
    return IconSize((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
  }

  // BitmapFactory rounds down to a power of two. Budget for both inputs and
  // the adaptive icon's intermediate and output canvases before decoding.
  fun sampleSize(limit: Int): Int = Integer.highestOneBit((edge / limit).coerceAtLeast(1))
}

internal fun iconEdgeLimit(heapBytes: Long): Int {
  // Two sampled layers can each be just under twice the final edge. Reserve
  // four more canvases for compositing and scaling, all in ARGB_8888.
  return kotlin.math.sqrt(heapBytes / 6.0 / (12 * 4)).toInt().coerceIn(1, MAX_EDGE)
}

internal fun compositeEdge(background: IconSize?, foreground: IconSize?, limit: Int): Int {
  return maxOf(background?.edge ?: VECTOR_EDGE, foreground?.edge ?: VECTOR_EDGE).coerceAtMost(limit)
}

private fun IconSource.readOriginal(context: Context, icon: Drawable): Bitmap {
  val limit = iconEdgeLimit(Runtime.getRuntime().maxMemory())
  val adaptive = icon as? AdaptiveIconDrawable
  val fallback = when (layer) {
    "foreground" -> adaptive?.foreground
    "background" -> adaptive?.background
    else -> icon
  } ?: icon
  val info = app
  if (info != null && info.icon != 0) {
    try {
      val resources = if (Build.VERSION.SDK_INT >= 31) {
        context.packageManager.getResourcesForApplication(info, Configuration().apply { densityDpi = DisplayMetrics.DENSITY_XXXHIGH })
      } else {
        context.packageManager.getResourcesForApplication(info)
      }
      if (adaptive == null) {
        resources.raster(info.icon)?.let { return it.render(resources, fallback, limit) }
      } else {
        val layers = resources.iconLayers(info.icon)
        if (layer != null) {
          layers[layer]?.let { return it.render(resources, fallback, limit) }
        } else {
          val background = layers["background"]
          val foreground = layers["foreground"]
          val size = compositeEdge(background?.size, foreground?.size, limit)
          return AdaptiveIconDrawable(
            background?.drawable(resources, adaptive.background, limit) ?: adaptive.background,
            foreground?.drawable(resources, adaptive.foreground, limit) ?: adaptive.foreground
          ).toBitmap(size, size, Bitmap.Config.ARGB_8888)
        }
      }
    } catch (error: CancellationException) {
      throw error
    } catch (error: Exception) {
      Timber.w(error, "Unable to read source icon")
    }
  }
  val size = minOf(VECTOR_EDGE, limit)
  return fallback.toBitmap(size, size, Bitmap.Config.ARGB_8888)
}

private class IconRaster(val size: IconSize, val open: () -> InputStream) {
  private fun decode(limit: Int): Bitmap {
    val options = BitmapFactory.Options().apply {
      inSampleSize = size.sampleSize(limit)
      inPreferredConfig = Bitmap.Config.ARGB_8888
      inScaled = false
    }
    return open().use { checkNotNull(BitmapFactory.decodeStream(it, null, options)) }
  }

  fun render(resources: Resources, preview: Drawable, limit: Int): Bitmap {
    val target = size.fit(limit)
    if (preview is DrawableWrapper) {
      return drawable(resources, preview, limit).toBitmap(target.width, target.height, Bitmap.Config.ARGB_8888)
    }
    val bitmap = decode(limit)
    return Bitmap.createScaledBitmap(bitmap, target.width, target.height, true)
  }

  fun drawable(resources: Resources, preview: Drawable?, limit: Int): Drawable {
    val original = BitmapDrawable(resources, decode(limit))
    // Keep inset/scale geometry on the private copy, replacing only the bitmap.
    if (preview !is DrawableWrapper) return original
    var inner: DrawableWrapper = preview
    while (inner.drawable is DrawableWrapper) inner = inner.drawable as DrawableWrapper
    inner.drawable = original
    return preview
  }
}

private fun Resources.iconLayers(icon: Int): Map<String, IconRaster> = buildMap {
  getXml(icon).use { xml ->
    var layer: String? = null
    while (xml.next() != XmlPullParser.END_DOCUMENT) {
      if (xml.eventType != XmlPullParser.START_TAG) continue
      if (xml.depth == 2) layer = xml.name.takeIf { it == "foreground" || it == "background" }
      val key = layer ?: continue
      // Only unwrap a single raster. A layer-list or selector must render as a whole.
      val attribute = when {
        xml.depth == 2 -> "drawable"

        xml.name == "bitmap" -> "src"

        xml.name in listOf("inset", "scale", "clip", "rotate") -> "drawable"

        else -> {
          layer = null
          continue
        }
      }
      val id = xml.getAttributeResourceValue(ANDROID_NS, attribute, 0)
      if (id == 0) continue
      layer = null
      raster(id)?.let { put(key, it) }
    }
  }
}

private fun Resources.raster(id: Int, depth: Int = 0): IconRaster? {
  if (depth >= 8) return null
  val value = TypedValue()
  getValueForDensity(id, DisplayMetrics.DENSITY_XXXHIGH, value, true)
  val path = value.string?.toString() ?: return null
  if (path.endsWith(".xml")) {
    assets.openXmlResourceParser(value.assetCookie, path).use { xml ->
      while (xml.next() != XmlPullParser.END_DOCUMENT) {
        if (xml.eventType != XmlPullParser.START_TAG) continue
        val attribute = when (xml.name) {
          "bitmap" -> "src"
          "inset", "scale", "clip", "rotate" -> "drawable"
          else -> return null
        }
        val child = xml.getAttributeResourceValue(ANDROID_NS, attribute, 0)
        if (child != 0) return raster(child, depth + 1)
      }
    }
    return null
  }

  // openRawResource resolves the asset cookie as well as the path. On older
  // Android versions only uncompressed overrides can be opened by cookie.
  val open = {
    if (Build.VERSION.SDK_INT >= 31) {
      openRawResource(id)
    } else {
      try {
        assets.openNonAssetFd(value.assetCookie, path).createInputStream()
      } catch (_: IOException) {
        openRawResource(id)
      }
    }
  }
  val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
  open().use { BitmapFactory.decodeStream(it, null, bounds) }
  if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
  return IconRaster(IconSize(bounds.outWidth, bounds.outHeight), open)
}

internal suspend fun saveSharedIcon(context: Context, source: Uri, destination: Uri) = withDocumentExportIo {
  val resolver = context.contentResolver
  checkNotNull(resolver.openInputStream(source)).use { input ->
    check(input.copyToDocument { resolver.openOutputStream(destination, "wt") })
  }
}
