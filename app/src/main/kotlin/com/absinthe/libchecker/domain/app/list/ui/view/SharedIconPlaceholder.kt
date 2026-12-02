package com.absinthe.libchecker.domain.app.list.ui.view

import android.content.res.ColorStateList
import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.Region
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.graphics.drawable.VectorDrawable
import android.os.Looper

internal class SharedIconPlaceholder(
  original: Drawable,
  private val source: AdaptiveIconDrawable
) : DrawableWrapper(original) {
  private var originalAppearance = true

  override fun getConstantState(): ConstantState? = drawable?.constantState

  // AdaptiveIconDrawable allocates its pixel buffer as soon as it receives nonempty bounds.
  // Keep the row's copy unallocated until its own geometry or pixels are actually needed.
  override fun onBoundsChange(bounds: Rect) = Unit

  private fun originalAtBounds(): Drawable = checkNotNull(drawable).also { it.bounds = bounds }

  private fun customizeOriginal() {
    drawable?.mutate()
    originalAppearance = false
  }

  override fun getOutline(outline: Outline) = originalAtBounds().getOutline(outline)

  override fun getTransparentRegion(): Region? = originalAtBounds().transparentRegion

  override fun getHotspotBounds(outRect: Rect) = originalAtBounds().getHotspotBounds(outRect)

  override fun onStateChange(state: IntArray): Boolean {
    // A fixed vector gradient can report isStateful even when every state draws identically.
    return super.onStateChange(state).also { changed -> if (changed) originalAppearance = false }
  }

  override fun onLevelChange(level: Int): Boolean = super.onLevelChange(level).also { changed -> if (changed) originalAppearance = false }

  override fun draw(canvas: Canvas) {
    if (
      originalAppearance && alpha == 255 && Looper.getMainLooper().isCurrentThread &&
      bounds.width() == source.bounds.width() && bounds.height() == source.bounds.height()
    ) {
      if (bounds.left == 0 && bounds.top == 0) {
        source.draw(canvas)
      } else {
        val save = canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        source.draw(canvas)
        canvas.restoreToCount(save)
      }
    } else {
      originalAtBounds().draw(canvas)
    }
  }

  override fun setTintList(tint: ColorStateList?) {
    if (tint != null) customizeOriginal()
    super.setTintList(tint)
  }

  override fun setColorFilter(colorFilter: ColorFilter?) {
    if (colorFilter != null) customizeOriginal()
    super.setColorFilter(colorFilter)
  }

  override fun applyTheme(theme: Resources.Theme) {
    customizeOriginal()
    super.applyTheme(theme)
  }

  override fun setAutoMirrored(mirrored: Boolean) {
    if (mirrored) customizeOriginal()
    drawable?.isAutoMirrored = mirrored
  }

  override fun isAutoMirrored(): Boolean = drawable?.isAutoMirrored == true

  companion object {
    fun prepareSource(original: Drawable?): AdaptiveIconDrawable? {
      if (
        original !is AdaptiveIconDrawable || original.background !is VectorDrawable ||
        original.foreground !is ColorDrawable || original.isAutoMirrored ||
        original.intrinsicWidth <= 0 || original.intrinsicHeight <= 0
      ) {
        return null
      }
      original.mutate()
      original.setBounds(0, 0, original.intrinsicWidth, original.intrinsicHeight)
      return original
    }
  }
}
