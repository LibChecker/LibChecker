package com.absinthe.libchecker.domain.settings.ui

import android.animation.AnimatorSet
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.View
import androidx.annotation.RequiresApi
import androidx.core.animation.doOnEnd
import androidx.core.graphics.withSave
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import com.absinthe.lc.rulesbundle.R as RuleR
import com.absinthe.libchecker.R
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.view.drawable.setG2Shape
import kotlin.math.min
import kotlin.math.roundToInt

/** A self-contained preview in a 320 × 170 viewport. No monitor or package access. */
class MonitorIntroPreview(context: Context, attrs: AttributeSet) : View(context, attrs) {
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val text = TextPaint(Paint.ANTI_ALIAS_FLAG)
  private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
  private val frame = Path().apply { setG2Shape(13f, 2f, 307f, 230f, 38f) }
  private val screen = Path().apply { setG2Shape(19f, 8f, 301f, 230f, 32f) }
  private val card = Path()
  private val appName = resources.getString(R.string.app_name).removeSuffix("-β")
  private val appIcon = context.getDrawable(R.mipmap.ic_launcher_round)?.apply { setBounds(0, 0, 108, 108) }
  private val iconMask = Path().apply { addCircle(23f, 19f, 11f, Path.Direction.CW) }
  private val google = context.getDrawable(RuleR.drawable.ic_lib_google)?.mutate()
  private val flutter = context.getDrawable(RuleR.drawable.ic_lib_flutter)?.mutate()
  private val blur by lazy { if (OsUtils.atLeastS()) ContentBlur() else null }
  private var scroll = 0f
  private var expansion = 1f
  private var mix = 1f
  private var visible = false
  private val restart = Runnable { play() }

  private fun phase(ms: Long, wait: Long, update: (Float) -> Unit) = ValueAnimator.ofFloat(0f, 1f).apply {
    duration = ms
    startDelay = wait
    interpolator = FastOutSlowInInterpolator()
    addUpdateListener {
      update(it.animatedValue as Float)
      invalidate()
    }
  }

  private val animation = AnimatorSet().apply {
    playSequentially(
      phase(600, 0) { scroll = it },
      phase(540, 0) { expansion = it },
      phase(600, 1460) { mix = it },
      phase(420, 1600) { expansion = 1f - it }
    )
    doOnEnd { if (visible) postDelayed(restart, 780) }
  }

  override fun onVisibilityAggregated(isVisible: Boolean) {
    super.onVisibilityAggregated(isVisible)
    visible = isVisible
    removeCallbacks(restart)
    if (isVisible) {
      if (!animation.isStarted) play()
    } else {
      animation.cancel()
    }
  }

  override fun onDetachedFromWindow() {
    visible = false
    removeCallbacks(restart)
    animation.cancel()
    super.onDetachedFromWindow()
  }

  private fun play() {
    val animate = ValueAnimator.areAnimatorsEnabled()
    scroll = 0f
    expansion = if (animate) 0f else 1f
    mix = expansion
    invalidate()
    if (animate) animation.start()
  }

  override fun onDraw(canvas: Canvas) {
    val scale = min(width / 320f, height / 170f)
    if (scale <= 0f) return
    canvas.withSave {
      translate((width - 320f * scale) / 2, (height - 170f * scale) / 2)
      scale(scale, scale)
      clipRect(0f, 0f, 320f, 170f)
      drawPath(frame, fill(0xff111113))
      drawPath(frame, stroke(0xff55555e))
      drawPath(screen, fill(0xff24242b))
      clipPath(screen)
      backgroundRows(this)
      if (expansion > 0f) drawCard(this, scale)
    }
  }

  private fun backgroundRows(canvas: Canvas) {
    for (i in 0..5) {
      val y = 24f + (i - scroll) * 34f
      canvas.drawCircle(49f, y, 10f, fill(0xff50505b))
      canvas.drawRoundRect(69f, y - 8f, 177f, y - 1f, 4f, 4f, fill(0xff60606c))
      canvas.drawRoundRect(69f, y + 3f, 136f, y + 8f, 3f, 3f, fill(0xff45454f))
      canvas.drawRoundRect(255f, y - 5f, 278f, y + 5f, 5f, 5f, fill(0xff9066c0))
    }
  }

  private fun drawCard(canvas: Canvas, scale: Float) {
    val half = 120f * expansion
    val top = 8f + 13f * expansion
    card.setG2Shape(160f - half, top, 160f + half, top + 82f * expansion, 19f * expansion)
    canvas.drawPath(card, fill(0xff101012))
    canvas.drawPath(card, stroke(0xff777780))
    if (expansion <= 0.6f) return
    canvas.withSave {
      clipPath(card)
      translate(40f, top)
      val alpha = ((expansion - 0.6f) / 0.4f).coerceIn(0f, 1f)
      if (alpha < 1f) saveLayerAlpha(0f, 0f, 240f, 82f, (alpha * 255).roundToInt())
      withSave {
        clipPath(iconMask)
        translate(12f, 8f)
        scale(22f / 108f, 22f / 108f)
        appIcon?.draw(this)
      }
      drawLine(12f, 37f, 228f, 37f, stroke(0xff55555d))
      val name = label(this, appName, 43f, 24f, 14f, 104f)
      val native = mix >= 0.5f
      val status = if (native) R.string.component_monitor_loading else R.string.component_monitor_starting
      label(this, resources.getString(status), 51f + name, 24f, 12f, 177f - name, true)
      translate(0f, 38f)
      val strength = 4f * mix * (1f - mix)
      if (strength == 0f) {
        drawRule(this, native)
      } else if (OsUtils.atLeastS() && isHardwareAccelerated && scale >= 0.1f) {
        blur?.draw(this, scale, strength, native) { drawRule(it, native) }
      } else {
        saveLayerAlpha(0f, 0f, 240f, 44f, (255 * (1f - strength)).roundToInt())
        drawRule(this, native)
      }
    }
  }

  private fun drawRule(canvas: Canvas, native: Boolean) {
    val icon = if (native) flutter else google
    icon?.setBounds(12, 10, 34, 32)
    icon?.draw(canvas)
    val kind = resources.getString(if (native) R.string.ref_category_native else R.string.ref_category_activity)
    text.textSize = 10f
    text.typeface = medium
    val tagWidth = (text.measureText(kind) + 14f).coerceIn(42f, 78f)
    canvas.drawRoundRect(228f - tagWidth, 12f, 228f, 31f, 10f, 10f, fill(0xff39393f))
    val inset = ((tagWidth - text.measureText(kind)) / 2).coerceAtLeast(7f)
    label(canvas, kind, 228f - tagWidth + inset, 25f, 10f, tagWidth - 14f)
    label(canvas, if (native) "Flutter" else "Google Play services", 43f, 19f, 13f, 177f - tagWidth)
    label(canvas, if (native) "libflutter.so" else "GoogleApiActivity", 43f, 34f, 11f, 177f - tagWidth, true)
  }

  private fun label(canvas: Canvas, value: String, x: Float, y: Float, size: Float, space: Float, muted: Boolean = false): Float {
    text.color = if (muted) 0xffb5b5bc.toInt() else Color.WHITE
    text.typeface = if (muted) Typeface.DEFAULT else medium
    text.textSize = size
    val line = if (text.measureText(value) <= space) value else TextUtils.ellipsize(value, text, space, TextUtils.TruncateAt.END).toString()
    canvas.drawText(line, x, y, text)
    return text.measureText(line)
  }

  private fun fill(argb: Long) = paint.apply {
    style = Paint.Style.FILL
    color = argb.toInt()
  }

  private fun stroke(argb: Long) = fill(argb).apply {
    style = Paint.Style.STROKE
    strokeWidth = 0.85f
  }

  @RequiresApi(31)
  private class ContentBlur {
    private val node = RenderNode("Monitor intro")
    private var recordedScale = 0f
    private var recordedNative = false
    private val effects = Array(7) { i ->
      if (i == 0) null else RenderEffect.createBlurEffect(i.toFloat(), i.toFloat(), Shader.TileMode.DECAL)
    }

    fun draw(canvas: Canvas, scale: Float, strength: Float, native: Boolean, content: (Canvas) -> Unit) {
      if (!node.hasDisplayList() || recordedScale != scale || recordedNative != native) {
        node.setPosition(0, 0, (240 * scale).roundToInt(), (44 * scale).roundToInt())
        val recording = node.beginRecording()
        try {
          recording.scale(scale, scale)
          content(recording)
        } finally {
          node.endRecording()
        }
        recordedScale = scale
        recordedNative = native
      }
      node.setRenderEffect(effects[(6 * strength).roundToInt()])
      node.setAlpha(1f - strength * 0.8f)
      canvas.scale(1 / scale, 1 / scale)
      canvas.drawRenderNode(node)
    }
  }
}
