package com.absinthe.libchecker.data.monitor

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Picture
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.view.Choreographer
import android.view.Surface
import android.view.SurfaceControl
import androidx.annotation.RequiresApi
import com.absinthe.libchecker.services.ComponentBadge
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.view.drawable.setG2Shape
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt

internal fun badgeTransitionMillis(fromWidth: Int, toWidth: Int): Int = if (fromWidth == toWidth) 800 else 360

@RequiresApi(Build.VERSION_CODES.Q)
internal class ComponentOverlay(private val failed: () -> Unit, private val dismissed: (Int) -> Unit) : Choreographer.FrameCallback {
  private val body = Path()
  private var settledWidth = 0f
  private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
  private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.WHITE
    style = Paint.Style.STROKE
    // Only the inner half (0.7dp) lands on the opaque card. Keep its silhouette intact.
    strokeWidth = (1.4f * Resources.getSystem().displayMetrics.density).coerceAtLeast(2f)
    blendMode = BlendMode.SRC_ATOP
  }
  private val image = Paint(Paint.FILTER_BITMAP_FLAG)
  private var liquid: LiquidMask? = null
  private val anchor = RectF()
  private var top = 0
  private var width = 0
  private var cardHeight = 0

  // A burst can start as a single match. Budget for its viewport once, before
  // posting the first frame, so neither direction has to replace the live Surface.
  private var bufferHeight = 0
  private val expansion = BadgeExpansion()
  private var hadButton = false
  private val hostHeight get() = cardHeight + if (expansion.enabled) ComponentBadge.BUTTON_SPACE else 0
  private var inputHeight = 0
  private var control: SurfaceControl? = null
  private var surface: Surface? = null
  private var target: Bitmap? = null
  private var previous: Bitmap? = null
  private var progress = 0f
  private var changes = 0
  private var blur: BadgeBlur? = null
  private var blurFailed = false
  private var blend = 1f
  private var transitionMillis = 0
  private var timingOnly = false
  private var opening = false
  private var scale = 1f
  private var last = 0L

  private var pressScale = 1f
  private var pressFrom = 1f
  private var pressTo = 1f
  private var pressStart = 0L
  private var pressDuration = 0f
  private val pressFrame = object : Choreographer.FrameCallback {
    override fun doFrame(frameTimeNanos: Long) {
      val t = ((frameTimeNanos - pressStart) / 1_000_000f / pressDuration).coerceIn(0f, 1f)
      val decay = if (t == 1f) 0f else (1f + 8f * t) * exp(-8f * t)
      pressScale = pressTo + (pressFrom - pressTo) * decay
      try {
        control?.let { place(it, originX, 0f, width, bufferHeight) }
        if (t < 1f) Choreographer.getInstance().postFrameCallback(this)
      } catch (_: Exception) {
        release()
        failed()
      }
    }
  }

  fun setHeld(held: Boolean, durationScale: Float) {
    val clock = Choreographer.getInstance()
    clock.removeFrameCallback(pressFrame)
    resetMotion()
    pressFrom = pressScale
    pressTo = if (held && durationScale > 0f) 0.96f else 1f
    if (pressFrom == pressTo) return
    pressDuration = ((if (held) 200f else 300f) * durationScale).coerceAtLeast(1f)
    pressStart = System.nanoTime()
    clock.postFrameCallback(pressFrame)
  }

  private fun clearPress() {
    Choreographer.getInstance().removeFrameCallback(pressFrame)
    pressTo = 1f
    if (pressScale == 1f) return
    pressScale = 1f
    control?.let { place(it, originX, 0f, width, bufferHeight) }
  }

  private var hardware = false
  private var input: SurfaceControl? = null
  private var placedHeight = 0
  private var remoteInput = false

  fun attachInput(layer: SurfaceControl, id: Int) {
    val badge = target
    if (generation != id || !opening || badge == null || input != null || !layer.isValid) {
      layer.release()
      return
    }
    detachInput()
    input = layer
    remoteInput = true
    updateInput(badge)
  }
  private var generation = 0
  private var motion: SwipeMotion? = null
  private var originX = 0f
  val dismissing get() = motion?.dismissing == true

  private fun detachInput() {
    input?.let { layer ->
      // The local SurfacePackage owns this handle, including across content changes.
      if (layer.isValid) SurfaceControl.Transaction().use { it.setVisibility(layer, false).reparent(layer, null).apply() }
    }
    if (remoteInput) input?.release()
    remoteInput = false
    input = null
    placedHeight = 0
  }

  private fun updateInput(badge: Bitmap) {
    val layer = input ?: return
    if (!opening || progress != 1f || inputHeight == placedHeight) return
    place(layer, (width - badge.width) / 2f, top.toFloat(), badge.width, inputHeight, parent = control)
    placedHeight = inputHeight
  }

  fun hitsButton(bottomFraction: Float) = expansion.hitsButton(bottomFraction, placedHeight)

  private fun place(layer: SurfaceControl, x: Float, y: Float, w: Int, h: Int, alpha: Float = 1f, parent: SurfaceControl? = null, scaleX: Float = 1f) {
    // Scale the parent around the visible card, not the taller reserved buffer.
    // The child touch surface inherits the same transform.
    val factor = if (parent == null) pressScale else 1f
    val px = x + (1f - factor) * w / 2f
    val py = y + (1f - factor) * (top + inputHeight / 2f)
    SurfaceControl.Transaction().use {
      if (OsUtils.atLeastT()) {
        it.setPosition(layer, px, py)
        it.setScale(layer, scaleX * factor, if (parent != null) h.toFloat() / hostHeight else factor)
      } else {
        val left = px.roundToInt()
        val top = py.roundToInt()
        val source = if (parent == null) null else Rect(0, 0, w, hostHeight)
        @Suppress("DEPRECATION")
        it.setGeometry(layer, source, Rect(left, top, left + (w * scaleX * factor).roundToInt(), top + (h * factor).roundToInt()), Surface.ROTATION_0)
      }
      if (parent != null) it.reparent(layer, parent)
      it.setLayer(layer, if (parent == null) 100000 else 1).setAlpha(layer, alpha).setVisibility(layer, true).apply()
    }
  }

  fun drag(id: Int, dx: Float, dy: Float, vx: Float, vy: Float, released: Boolean) {
    val badge = target ?: return
    if (id != generation || !opening || dismissing) return
    if (pressScale != 1f || pressTo != 1f) clearPress()
    // Always deliver UP to the axis lock, including when a swipe is active.
    if (expansion.scroll(dx, dy, released)) {
      resetMotion()
      val clock = Choreographer.getInstance()
      clock.removeFrameCallback(this)
      clock.postFrameCallback(this)
      return
    }
    if (expansion.animating) return
    if (previous != null) {
      try {
        finishTransition()
        draw()
      } catch (_: Exception) {
        release()
        failed()
        return
      }
    }
    val swipe = motion ?: SwipeMotion().also { motion = it }
    val w = badge.width.toFloat()
    val h = inputHeight.toFloat()
    swipe.move(dx, dy, w, h)
    if (released) {
      swipe.release(vx, vy, w, h, top.toFloat())
      last = System.nanoTime()
    }
    val clock = Choreographer.getInstance()
    clock.removeFrameCallback(this)
    clock.postFrameCallback(this)
  }

  private fun resetMotion() {
    if (motion == null) return
    control?.let { place(it, originX, 0f, width, bufferHeight) }
    motion = null
  }

  private fun moveLayer(swipe: SwipeMotion) {
    val distance = -swipe.y / (top + inputHeight)
    val alpha = 1f - smooth((distance - 0.12f) / 0.82f)
    if (swipe.dismissing && (alpha <= 0.01f || !swipe.settling)) {
      release()
      dismissed(generation)
      return
    }
    place(control ?: return, originX + swipe.leftOffset(width), swipe.y, width, bufferHeight, alpha, scaleX = 1f + swipe.stretch)
    if (swipe.settling) Choreographer.getInstance().postFrameCallback(this)
  }

  // First HWUI submission initializes the renderer and the alpha shader.
  // Pay that once at session startup on an invisible, disposable surface.
  fun prepare() {
    hardware = runCatching {
      val layer = SurfaceControl.Builder().setName("LibChecker warmup").setBufferSize(64, 64).build()
      try {
        val output = Surface(layer)
        try {
          val mask = LiquidMask(64, 64, 6f)
          val hole = RectF(26f, 2f, 38f, 14f)
          body.addCircle(32f, 28f, 10f, Path.Direction.CW)
          repeat(2) {
            val canvas = output.lockHardwareCanvas()
            try {
              canvas.drawColor(0, PorterDuff.Mode.CLEAR)
              mask.draw(canvas, hole, body, 10f, 18f, 1f)
            } finally {
              output.unlockCanvasAndPost(canvas)
            }
          }
        } finally {
          output.release()
        }
      } finally {
        layer.release()
      }
    }.isSuccess
  }

  // A late measurement belongs to the visible frame. Keep its gesture, layer and deadline.
  fun updateTiming(content: Bitmap, id: Int) {
    val old = target ?: return
    if (generation != id || !opening || dismissing || content.width != old.width || content.height != old.height) return
    target = content
    if (motion != null || scale <= 0f) {
      draw()
    } else if (progress == 1f && previous == null) {
      previous = old
      timingOnly = true
      changes = ComponentBadge.SUBTITLE
      transitionMillis = 160
      blend = 0f
      last = System.nanoTime()
      Choreographer.getInstance().postFrameCallback(this)
    }
  }

  fun display(content: Bitmap?, origin: RectF?, cardTop: Int, bufferWidth: Int, durationScale: Float, changedRows: Int, touchLayer: SurfaceControl?, id: Int, expandable: Boolean, maxExtraRows: Int) {
    clearPress()
    generation = id
    timingOnly = false
    hadButton = expansion.enabled
    expansion.reset(expandable || (content == null && hadButton))
    detachInput()
    resetMotion()
    if (content == null && target == null) return
    val clock = Choreographer.getInstance()
    clock.removeFrameCallback(this)
    val openingComplete = opening && progress == 1f && target != null
    opening = content != null
    if (content != null) {
      requireNotNull(origin)
      val extra = if (maxExtraRows > 0) ComponentBadge.BUTTON_SPACE + maxExtraRows * 48.dp else 0
      val requiredHeight = cardTop + content.height + maxOf(content.height / 4, extra)
      if (width != bufferWidth || bufferHeight != requiredHeight || top != cardTop || cardHeight != content.height || anchor != origin) {
        release()
        width = bufferWidth
        top = cardTop
        cardHeight = content.height
        bufferHeight = requiredHeight
        anchor.set(origin)
      }
      if (control == null) createSurface()
      input = touchLayer
      changes = changedRows
      previous = target?.takeIf { openingComplete && changedRows != 0 }
      previous?.let { transitionMillis = badgeTransitionMillis(it.width, content.width) }
      target = content
      blend = if (previous == null) 1f else 0f
    } else {
      finishTransition()
    }
    last = System.nanoTime()
    scale = if (anchor.isEmpty && previous == null) 0f else durationScale
    if (scale <= 0f) {
      progress = if (opening) 1f else 0f
      finishTransition()
      if (opening) draw() else release()
    } else {
      clock.postFrameCallback(this)
    }
  }

  private fun createSurface() {
    val layer = SurfaceControl.Builder()
      .setName("LibChecker component")
      .setFormat(PixelFormat.RGBA_8888)
      .setBufferSize(width, bufferHeight)
      .build()
    control = layer
    surface = Surface(layer)
    originX = anchor.centerX() - width / 2f
    place(layer, originX, 0f, width, bufferHeight)
  }

  fun resize(rows: List<Picture>, visible: Int, id: Int, durationScale: Float): Boolean {
    // Keep the original local or remote input host throughout both animations.
    // A missing or stale host must never leave presentation pinned.
    if (id != generation || !opening || dismissing || input?.isValid != true || placedHeight == 0) return false
    resetMotion()
    expansion.resize(rows, visible)
    scale = durationScale
    last = System.nanoTime()
    if (scale <= 0f) {
      expansion.advance(Float.MAX_VALUE)
      finishTransition()
    }
    draw()
    val clock = Choreographer.getInstance()
    clock.removeFrameCallback(this)
    if (expansion.animating || blend < 1f) clock.postFrameCallback(this)
    return true
  }

  override fun doFrame(frameTimeNanos: Long) {
    try {
      val now = maxOf(last, frameTimeNanos)
      val elapsed = (now - last).coerceAtLeast(0) / 1000000000f
      motion?.let {
        last = now
        if (it.settling) {
          it.advance(elapsed)
          if (!it.settling && !it.dismissing) motion = null
        }
        moveLayer(it)
        return
      }
      val dt = if (scale > 0f) elapsed * 1000f / scale else 0f
      expansion.advance(dt)
      last = now
      progress = (progress + dt / (if (opening) 540f else -420f)).coerceIn(0f, 1f)
      if (previous != null) {
        blend = min(1f, blend + dt / transitionMillis)
        if (blend >= 1f) finishTransition()
      }
      if (progress <= 0f && !opening) {
        release()
        return
      }
      draw()
      if (!opening || progress < 1f || blend < 1f || expansion.animating) Choreographer.getInstance().postFrameCallback(this)
    } catch (_: Exception) {
      release()
      failed()
    }
  }

  private fun finishTransition() {
    previous = null
    blend = 1f
    if (OsUtils.atLeastS()) blur?.clear()
  }

  private fun release() {
    Choreographer.getInstance().removeFrameCallback(pressFrame)
    pressScale = 1f
    detachInput()
    motion = null
    liquid = null
    settledWidth = 0f
    surface?.release()
    surface = null
    control?.release()
    control = null
    target = null
    finishTransition()
    progress = 0f
  }

  private fun draw() {
    val output = surface ?: return
    val canvas = if (hardware) output.lockHardwareCanvas() else output.lockCanvas(null)
    try {
      canvas.drawColor(0, PorterDuff.Mode.CLEAR)
      drawDrop(canvas, target ?: return)
    } finally {
      output.unlockCanvasAndPost(canvas)
    }
    updateInput(target ?: return)
  }

  internal fun drawDrop(canvas: Canvas, badge: Bitmap) {
    val x = width / 2f
    val h = cardHeight.toFloat()
    val r = min(anchor.height(), anchor.width()) / 2f
    val p = progress
    val merge = smooth(blend)
    val old = previous
    val endWidth = badge.width + ((old?.width ?: badge.width) - badge.width) * (1 - merge)
    // Move the round lobe away from the camera before unfolding the card.
    // Both directions use the same geometry, including mid-flight reversals.
    val travel = smooth(p / 0.72f)
    val unfold = smooth((p - 0.49f) / 0.36f)
    val settle = smooth((p - 0.69f) / 0.31f)
    val seed = min(r * 0.5f, h / 4f)
    // Keep the drop compact until detachment, then make room for the subtitle.
    val halfH = seed + (h * (0.40f + 0.10f * unfold) - seed) * travel
    val halfW = halfH + (endWidth / 2 - halfH) * unfold
    val start = anchor.bottom - r - seed
    val drift = h * 0.10f * (travel - settle)
    val edge = start + (top - start) * travel + drift
    val y = edge + halfH
    val radius = halfH * (1f - 0.40f * unfold)
    // Same-width content transitions reuse the exact settled G2 outline.
    val button = when {
      old != null && !timingOnly && hadButton != expansion.enabled -> if (expansion.enabled) merge else 1f - merge
      expansion.enabled -> 1f
      else -> 0f
    }
    val footer = ComponentBadge.BUTTON_SPACE * button * unfold
    inputHeight = cardHeight + footer.roundToInt() + expansion.visibleHeight
    if (footer > 0f) {
      expansion.outline(body, x, halfW, edge, y + halfH + footer, radius)
      settledWidth = 0f
    } else if (p != 1f || endWidth != settledWidth) {
      body.setG2Shape(x - halfW, edge, x + halfW, y + halfH, radius, cornerSmoothing = unfold)
      settledWidth = if (p == 1f) endWidth else 0f
    }
    val pull = 1f - smooth((p - 0.38f) / 0.33f)
    if (pull > 0f) {
      val mask = liquid ?: LiquidMask(width, bufferHeight, r).also { liquid = it }
      mask.draw(canvas, anchor, body, halfH, edge, pull)
    } else {
      canvas.drawPath(body, ink)
      // Let the camera bridge separate before the rim appears.
      border.alpha = (56 * smooth((p - 0.71f) / 0.19f)).roundToInt()
      canvas.drawPath(body, border)
    }
    val opacity = smooth((p - 0.59f) / 0.26f)
    if (opacity == 0f) return
    canvas.save()
    canvas.translate(x, y)
    val zoom = min(1f, halfW * 2 / endWidth) * (0.93f + 0.07f * opacity)
    canvas.scale(zoom, zoom)
    canvas.clipRect(-endWidth / 2f, -h / 2, endWidth / 2f, h / 2)
    if (old == null) {
      drawContent(canvas, badge, opacity, endWidth)
    } else {
      drawTransition(canvas, old, badge, endWidth, merge)
    }
    canvas.restore()
    if (button > 0f) {
      expansion.draw(canvas, x, y, endWidth, h, zoom, opacity * button, footer)
    }
  }

  private fun drawTransition(canvas: Canvas, old: Bitmap, next: Bitmap, contentWidth: Float, mix: Float) {
    val h = next.height.toFloat()
    val left = -contentWidth / 2
    val top = -h / 2
    // The separator is at 39dp on a 94dp badge. Keep it out of the blur pass.
    val divider = h * 39 / 94
    val start = when {
      timingOnly -> (h * 67 / 94).roundToInt()
      changes and ComponentBadge.APP != 0 -> 0
      changes and ComponentBadge.RULE != 0 -> (h * 41 / 94).roundToInt()
      changes and ComponentBadge.SUBTITLE != 0 -> (h * 65 / 94).roundToInt()
      else -> next.height
    }
    canvas.translate(left, top)
    if (start > 0) {
      canvas.save()
      canvas.clipRect(0f, 0f, contentWidth, start.toFloat())
      if (changes and ComponentBadge.HEADER != 0) {
        val titleLeft = h * 50 / 94
        canvas.save()
        canvas.clipRect(titleLeft, 0f, contentWidth, divider - 2f)
        image.alpha = (255 * (1f - mix)).roundToInt()
        canvas.drawBitmap(old, 0f, 0f, image)
        image.alpha = (255 * mix).roundToInt()
        canvas.drawBitmap(next, 0f, 0f, image)
        canvas.restore()
        canvas.clipOutRect(titleLeft, 0f, contentWidth, divider - 2f)
      }
      canvas.drawBitmap(next, 0f, 0f, null)
      canvas.restore()
    }
    if (start == next.height) return
    canvas.clipRect(0f, start.toFloat(), contentWidth, h)
    if (start == 0) {
      canvas.save()
      canvas.clipRect(0f, divider - 2f, contentWidth, divider + 2f)
      canvas.drawBitmap(next, 0f, 0f, null)
      canvas.restore()
      canvas.clipOutRect(0f, divider - 2f, contentWidth, divider + 2f)
    }
    if (!timingOnly && OsUtils.atLeastS() && canvas.isHardwareAccelerated && !blurFailed) {
      canvas.save()
      try {
        val effect = blur ?: BadgeBlur().also { blur = it }
        effect.draw(canvas, old, next, start, mix)
        return
      } catch (_: RuntimeException) {
        blurFailed = true
        blur = null
      } finally {
        canvas.restore()
      }
    }
    image.alpha = (255 * (1f - mix)).roundToInt()
    canvas.drawBitmap(old, 0f, 0f, image)
    image.alpha = (255 * mix).roundToInt()
    val rise = if (timingOnly) (1f - mix) * h * 2 / 94 else 0f
    canvas.drawBitmap(next, 0f, rise, image)
  }

  private fun drawContent(canvas: Canvas, bitmap: Bitmap, opacity: Float, contentWidth: Float) {
    image.alpha = (255 * opacity).toInt().coerceIn(0, 255)
    canvas.drawBitmap(bitmap, -contentWidth / 2f, -bitmap.height / 2f, image)
  }

  private fun smooth(value: Float): Float {
    val t = value.coerceIn(0f, 1f)
    return t * t * (3 - 2 * t)
  }
}
