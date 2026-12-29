package com.absinthe.libchecker.utils.extensions

import android.animation.ValueAnimator
import android.content.ClipData
import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.text.Spannable
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.view.TouchDelegate
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.toBitmap
import androidx.core.view.children
import androidx.core.view.isVisible
import com.absinthe.libchecker.BuildConfig
import com.absinthe.libchecker.R
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.utils.OsUtils
import com.google.android.material.card.MaterialCardView
import com.google.android.material.shape.ShapeAppearanceModel
import com.google.android.material.shape.SuperEllipseCornerTreatment
import java.io.File
import timber.log.Timber

fun View.setLongClickCopiedToClipboard(text: CharSequence) {
  setOnLongClickListener {
    context.copyToClipboard(text)
    true
  }
}

val Number.dp: Int get() = (toInt() * Resources.getSystem().displayMetrics.density).toInt()

var View.paddingStartCompat: Int
  set(value) {
    setPadding(value, paddingTop, paddingEnd, paddingBottom)
  }
  get() = paddingStart

var View.paddingTopCompat: Int
  set(value) {
    setPadding(paddingStart, value, paddingEnd, paddingBottom)
  }
  get() = paddingTop

fun View.addPaddingTop(padding: Int) {
  setPadding(paddingStart, paddingTop + padding, paddingEnd, paddingBottom)
}

var View.paddingBottomCompat: Int
  set(value) {
    setPadding(paddingStart, paddingTop, paddingEnd, value)
  }
  get() = paddingBottom

fun TextView.tintHighlightText(highlightText: String, rawText: CharSequence) {
  val start = rawText.indexOf(highlightText, 0, true)
  if (start >= 0) {
    val spannableString = SpannableString(rawText)
    val color = context.getColorByAttr(androidx.appcompat.R.attr.colorPrimary)
    spannableString.setSpan(
      ForegroundColorSpan(color),
      start,
      start + highlightText.length,
      Spannable.SPAN_INCLUSIVE_EXCLUSIVE
    )
    text = spannableString
  } else {
    text = rawText
  }
}

internal fun TextView.setOrHighlightText(text: CharSequence, highlightText: String) {
  if (highlightText.isNotBlank()) {
    tintHighlightText(highlightText, text)
  } else {
    this.text = text
  }
}

fun TextView.tintTextToPrimary() {
  val spannableString = SpannableString(text)
  val color = context.getColorByAttr(androidx.appcompat.R.attr.colorPrimary)
  spannableString.setSpan(
    ForegroundColorSpan(color),
    0,
    spannableString.length,
    Spannable.SPAN_INCLUSIVE_EXCLUSIVE
  )
  text = spannableString
}

fun TextView.applySingleLineEndEllipsize() {
  maxLines = 1
  ellipsize = TextUtils.TruncateAt.END
}

fun TextView.applyCondensedTypeface() {
  typeface = Typeface.create(SANS_SERIF_CONDENSED, Typeface.NORMAL)
}

fun TextView.applyCondensedSingleLine() {
  applySingleLineEndEllipsize()
  applyCondensedTypeface()
  letterSpacing = 0f
}

private const val SANS_SERIF_CONDENSED = "sans-serif-condensed"

fun ViewGroup.setAlphaForAll(alpha: Float) = children.forEach {
  it.alpha = alpha
}

internal fun ViewGroup.setSingleChild(child: View) {
  if (childCount == 1 && getChildAt(0) === child) {
    return
  }
  (child.parent as? ViewGroup)?.removeView(child)
  removeAllViews()
  addView(child)
}

fun TextView.startStrikeThroughAnimation(): ValueAnimator {
  val span = SpannableString(text)
  val strikeSpan = StrikethroughSpan()
  val animator = ValueAnimator.ofInt(text.length)
  animator.addUpdateListener {
    span.setSpan(strikeSpan, 0, it.animatedValue as Int, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    text = span
    invalidate()
  }
  animator.interpolator = AccelerateDecelerateInterpolator()
  animator.duration = 1000
  animator.start()
  return animator
}

fun TextView.reverseStrikeThroughAnimation(): ValueAnimator {
  val span = SpannableString(text.toString())
  val strikeSpan = StrikethroughSpan()
  val animator = ValueAnimator.ofInt(text.length, 0)
  animator.addUpdateListener {
    span.setSpan(strikeSpan, 0, it.animatedValue as Int, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    text = span
    invalidate()
  }
  animator.interpolator = AccelerateDecelerateInterpolator()
  animator.duration = 1000
  animator.start()
  return animator
}

fun ImageView.copyToClipboard() {
  val bitmap = runCatching { drawable.toBitmap() }.getOrNull() ?: return
  context.copyBitmapToClipboard(bitmap)
}

fun Context.copyBitmapToClipboard(bitmap: Bitmap) {
  val iconFile = File(requireAvailableCacheDir(), Constants.TEMP_ICON)
  if (!iconFile.exists()) {
    iconFile.createNewFile()
  }
  iconFile.outputStream().use {
    bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
  }
  val uri = FileProvider.getUriForFile(
    this,
    BuildConfig.APPLICATION_ID + ".fileprovider",
    iconFile
  )
  copyToClipboard(ClipData.newUri(contentResolver, Constants.TEMP_ICON, uri))
}

fun TextView.addStrikeThroughSpan() {
  val span = SpannableString(text)
  span.setSpan(StrikethroughSpan(), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
  text = span
}

fun View.isRtl(): Boolean {
  return layoutDirection == View.LAYOUT_DIRECTION_RTL
}

fun View?.visibleWidth() = if (this != null && isVisible) measuredWidth else 0
fun View?.visibleHeight() = if (this != null && isVisible) measuredHeight else 0

/**
 * Expands [target]'s touch area to at least [minSize] on both dimensions by
 * installing a [TouchDelegate] on this parent. Call from [ViewGroup.onLayout]
 * after the target has been laid out, and only while the target is visible.
 */
fun ViewGroup.expandChildTouchTarget(target: View, minSize: Int) {
  val bounds = Rect().also(target::getHitRect)
  val horizontalExpansion = ((minSize - bounds.width()) / 2).coerceAtLeast(0)
  val verticalExpansion = ((minSize - bounds.height()) / 2).coerceAtLeast(0)
  bounds.inset(-horizontalExpansion, -verticalExpansion)
  touchDelegate = TouchDelegate(bounds, target)
}

fun View.animatedBlurAction(action: () -> Unit): ValueAnimator {
  var hasActed = false
  var supportBlur = OsUtils.atLeastS()
  val animator = ValueAnimator.ofFloat(0f, 16f).apply {
    duration = 300L
    interpolator = LinearInterpolator()
    repeatCount = 1
    repeatMode = ValueAnimator.REVERSE

    addUpdateListener { animation ->
      val blurRadius = animation.animatedValue as Float
      val progress = animation.animatedFraction
      if (supportBlur) {
        runCatching {
          setRenderEffect(
            RenderEffect.createBlurEffect(
              blurRadius,
              blurRadius,
              Shader.TileMode.DECAL
            )
          )
        }.onFailure {
          supportBlur = false
          Timber.w(it, "RenderEffect blur failed, falling back to alpha animation")
        }
      } else {
        alpha = 1f - progress
      }
      if (animation.animatedFraction > 0.95f && !hasActed) {
        hasActed = true
        action()
      }
    }
  }
  animator.start()
  return animator
}

internal fun View.applyDiffuseElevation() {
  elevation = 12.dp.toFloat()
  if (OsUtils.atLeastP()) {
    outlineAmbientShadowColor = 0xB3000000.toInt()
    outlineSpotShadowColor = 0x50000000
  }
}

fun MaterialCardView.setSmoothRoundCorner(radius: Int) {
  val radius = radius.toFloat()
  val shape = ShapeAppearanceModel.builder()
    .setAllCorners(SuperEllipseCornerTreatment(radius))
    .build()

  shapeAppearanceModel = shape
}

internal fun View.isRepeatedClick(): Boolean {
  val now = SystemClock.elapsedRealtime()
  val last = getTag(R.id.last_click_time) as? Long
  if (last != null && now - last < 1000L) return true
  setTag(R.id.last_click_time, now)
  return false
}
