package com.absinthe.libchecker.utils

import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toDrawable
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot

// Systematic BCH(31,16,7). The mask breaks up long runs in nearby build numbers.
internal fun ciWord(version: Int): Int {
  require(version in 0..0xffff)
  val payload = version shl 15
  var remainder = payload
  for (bit in 30 downTo 15) {
    if (remainder and (1 shl bit) != 0) {
      remainder = remainder xor (0x8faf shl (bit - 15))
    }
  }
  return payload xor remainder xor 0x4da59cd3
}

internal fun Drawable.markCiVersion(resources: Resources, version: Int): Drawable {
  if (version !in 0..0xffff) return this
  val word = ciWord(version)
  val size = intrinsicWidth
  val bitmap = createBitmap(size, size)
  draw(Canvas(bitmap))
  val pixels = IntArray(size * size)
  bitmap.getPixels(pixels, 0, size, 0, 0, size, size)
  for (i in pixels.indices) {
    val x = i % size + 0.5 - size / 2.0
    val y = i / size + 0.5 - size / 2.0
    // Keep the letters and antialiased boundaries of ic_ci_label intact.
    val radius = hypot(x, y)
    if (radius !in (size * 0.4152 + 0.5)..(size * 0.5 - 0.5)) continue
    val sector = ((atan2(x, -y) / (2 * PI) + 1) * 31).toInt() % 31
    val delta = if (word and (1 shl sector) == 0) -12 else 12
    val gray = (Color.red(pixels[i]) + delta).coerceIn(0, 255)
    pixels[i] = Color.argb(Color.alpha(pixels[i]), gray, gray, gray)
  }
  bitmap.setPixels(pixels, 0, size, 0, 0, size, size)
  return bitmap.toDrawable(resources).apply { setBounds(0, 0, size, size) }
}
