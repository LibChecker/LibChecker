package com.absinthe.libchecker.domain.snapshot.timenode.ui.view

import android.animation.Keyframe
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.R as AppCompatR
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.animation.doOnEnd
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.snapshot.timenode.model.DayContribution
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotContributionData
import com.absinthe.libchecker.domain.snapshot.timenode.model.toSnapshotDate
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.ComputeSnapshotContributionsUseCase
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.styledTextView
import com.google.android.material.R as MaterialR
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.shape.ShapeAppearanceModel
import com.google.android.material.shape.SuperEllipseCornerTreatment
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.daysUntil
import kotlinx.datetime.plus
import kotlinx.datetime.toJavaLocalDate

class SnapshotContributionWallView(context: Context) : LinearLayout(context) {

  private var contributionData: SnapshotContributionData? = null
  private var currentSnapshotTimestamp: Long? = null
  private var onDayClickListener: ((DayContribution, Rect) -> Unit)? = null

  private val titleView = context.styledTextView(R.style.TextView_SansSerifCondensedMedium).apply {
    layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
    text = context.getString(
      R.string.snapshot_contribution_recent_days,
      ComputeSnapshotContributionsUseCase.RECENT_DAYS_COUNT
    )
  }

  private val statsView = AppCompatTextView(context).apply {
    layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    setTextColor(context.getColorByAttr(android.R.attr.textColorSecondary))
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
  }

  // Reserve the localized count and caption at the current width and font scale.
  // INVISIBLE labels participate in measurement without exposing placeholder text.
  private val countSample = resources.getQuantityString(
    R.plurals.snapshot_contribution_updates_count,
    Int.MAX_VALUE,
    Int.MAX_VALUE
  )

  private fun reservedLabel(label: AppCompatTextView, sample: String): FrameLayout = FrameLayout(context).apply {
    layoutParams = label.layoutParams
    val sizingLabel = AppCompatTextView(context).apply {
      setTextSize(TypedValue.COMPLEX_UNIT_PX, label.textSize)
      text = sample
      hint = label.text
      visibility = INVISIBLE
    }
    addView(sizingLabel, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    addView(label, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
  }

  private val headerLayout = LinearLayout(context).apply {
    orientation = HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    val padding = 12.dp
    setPadding(padding, 4.dp, padding, 4.dp)
    addView(titleView)
    statsView.gravity = Gravity.END
    addView(reservedLabel(statsView, countSample))
  }

  private val gridView = ContributionGridView(context)

  private val detailView = AppCompatTextView(context).apply {
    layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    setTextColor(context.getColorByAttr(android.R.attr.textColorSecondary))
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
    gravity = Gravity.CENTER
    text = context.getString(R.string.snapshot_contribution_hint)
  }

  init {
    orientation = VERTICAL
    val cardPadding = 12.dp
    setPadding(cardPadding, 4.dp, cardPadding, 4.dp)
    addView(headerLayout)
    addView(gridView)
    val caption = reservedLabel(
      detailView,
      context.getString(R.string.snapshot_contribution_tile_detail_with_snapshot, "2000-12-31", countSample)
    )
    caption.setPadding(12.dp, 4.dp, 12.dp, 8.dp)
    addView(caption)
  }

  fun bind(
    data: SnapshotContributionData?,
    selectedDate: LocalDate? = null
  ) {
    contributionData = data
    statsView.text = data?.let {
      resources.getQuantityString(R.plurals.snapshot_contribution_updates_count, it.totalUpdates, it.totalUpdates)
    }

    val targetTimestamp = selectedDate?.let { data?.days?.get(it)?.snapshotTimestamp }
    if (currentSnapshotTimestamp != null && targetTimestamp != null && currentSnapshotTimestamp != targetTimestamp) {
      gridView.animateSnapshotHighlight(targetTimestamp)
    }
    if (targetTimestamp != null) {
      currentSnapshotTimestamp = targetTimestamp
    }

    gridView.setData(data, selectedDate)
    detailView.visibility = if (data == null) INVISIBLE else VISIBLE
    updateDetailText(selectedDate?.let { data?.days?.get(it) })
  }

  fun scrollToSnapshot(timestamp: Long) {
    val data = contributionData ?: return
    val targetDate = timestamp.toSnapshotDate(TimeZoneContext.System.currentTimeZone())
    gridView.setSelectedDate(targetDate)
    updateDetailText(data.days[targetDate])
    if (currentSnapshotTimestamp != timestamp) {
      currentSnapshotTimestamp = timestamp
      gridView.animateSnapshotHighlight(timestamp)
    }
  }

  fun setOnDayClickListener(listener: (DayContribution, Rect) -> Unit) {
    onDayClickListener = listener
  }

  private fun updateDetailText(dayContribution: DayContribution?) {
    if (dayContribution == null) {
      detailView.text = context.getString(R.string.snapshot_contribution_hint)
      return
    }

    detailView.text = describeDay(dayContribution)
  }

  private fun describeDay(dayContribution: DayContribution): String {
    val dateStr = dayContribution.date.toJavaLocalDate().format(DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.getDefault()))
    val updateStr = resources.getQuantityString(
      R.plurals.snapshot_contribution_updates_count,
      dayContribution.updateCount,
      dayContribution.updateCount
    )

    return if (dayContribution.isSnapshotDay) {
      context.getString(R.string.snapshot_contribution_tile_detail_with_snapshot, dateStr, updateStr)
    } else {
      context.getString(R.string.snapshot_contribution_tile_detail, dateStr, updateStr)
    }
  }

  private inner class ContributionGridView(context: Context) : View(context) {

    private var data: SnapshotContributionData? = null
    private var selectedDate: LocalDate? = null
    private var animatingSnapshotTimestamp: Long? = null
    private var highlightProgress: Float = 0f
    private var highlightAnimator: ValueAnimator? = null

    private var revealPending = false
    private var revealProgress = 1f
    private val revealAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
      duration = 420L
      interpolator = null // Tile timing is derived from its position in the grid.
      addUpdateListener {
        revealProgress = it.animatedValue as Float
        invalidate()
      }
    }

    private val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      style = Paint.Style.FILL
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      style = Paint.Style.STROKE
      strokeWidth = 2.dp.toFloat()
    }

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      style = Paint.Style.FILL
    }

    private val tilePath = Path()
    private val strokePath = Path()
    private val tileRect = RectF()
    private val radiiArray = FloatArray(8)

    private val defaultTileRadius = 4f * context.resources.displayMetrics.density
    private val largeCornerRadius = 14f * context.resources.displayMetrics.density
    private val tileGap = 3f * context.resources.displayMetrics.density

    private val gestureDetector = GestureDetector(
      context,
      object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onSingleTapUp(e: MotionEvent): Boolean {
          return activate(dayAt(e.x, e.y))
        }
      }
    )

    private val accessibility = object : ExploreByTouchHelper(this) {
      override fun getVirtualViewAt(x: Float, y: Float): Int = dayAt(x, y)

      override fun getVisibleVirtualViews(virtualViewIds: MutableList<Int>) {
        for (id in 0 until dayCount()) virtualViewIds.add(id)
      }

      override fun onPopulateNodeForVirtualView(virtualViewId: Int, node: AccessibilityNodeInfoCompat) {
        val day = dayForId(virtualViewId)
        node.contentDescription = day?.let(::describeDay) ?: context.getString(R.string.snapshot_contribution_hint)
        node.className = Button::class.java.name
        setBoundsInScreenFromBoundsInParent(node, boundsForDay(virtualViewId))
        node.isClickable = day != null
        node.isSelected = day != null && day.date == selectedDate
        if (day != null) node.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK)
      }

      override fun onPerformActionForVirtualView(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
        return action == AccessibilityNodeInfoCompat.ACTION_CLICK && activate(virtualViewId)
      }

      override fun onVirtualViewKeyboardFocusChanged(virtualViewId: Int, hasFocus: Boolean) {
        invalidate()
      }
    }

    private fun dayCount(): Int = data?.let {
      (it.startDate.daysUntil(it.endDate) + 1).coerceAtLeast(0)
    } ?: 0

    private fun dayForId(id: Int): DayContribution? {
      val currentData = data ?: return null
      if (id !in 0 until dayCount()) return null
      val date = currentData.startDate.plus(id, DateTimeUnit.DAY)
      return currentData.days[date] ?: DayContribution(date)
    }

    // The recent 120 days span 18 columns even after alignment to the first Monday.
    private fun columnCount(): Int {
      val days = if (data == null) ComputeSnapshotContributionsUseCase.RECENT_DAYS_COUNT else dayCount()
      return (days + 6) / 7
    }

    private fun tileSize(viewWidth: Int = width): Float {
      val cols = columnCount()
      return if (cols > 0) {
        ((viewWidth - paddingStart - paddingEnd - (cols - 1) * tileGap) / cols).coerceAtLeast(0f)
      } else {
        0f
      }
    }

    private fun boundsForDay(id: Int): Rect {
      val size = tileSize()
      val step = size + tileGap
      val left = paddingStart + id / 7 * step
      val top = paddingTop + id % 7 * step
      return Rect(left.toInt(), top.toInt(), (left + size).toInt(), (top + size).toInt())
    }

    private fun dayAt(x: Float, y: Float): Int {
      val size = tileSize()
      val step = size + tileGap
      val relX = x - paddingStart
      val relY = y - paddingTop
      if (size <= 0f || relX < 0f || relY < 0f) return ExploreByTouchHelper.INVALID_ID
      val col = (relX / step).toInt()
      val row = (relY / step).toInt()
      val id = col * 7 + row
      return if (col in 0 until (dayCount() + 6) / 7 && row in 0..6 &&
        relX % step < size && relY % step < size && dayForId(id) != null
      ) {
        id
      } else {
        ExploreByTouchHelper.INVALID_ID
      }
    }

    private fun activate(id: Int): Boolean {
      val day = dayForId(id) ?: return false
      selectedDate = day.date
      invalidate()
      accessibility.invalidateRoot()
      updateDetailText(day)
      val location = IntArray(2).also(::getLocationOnScreen)
      val anchor = boundsForDay(id).apply { offset(location[0], location[1]) }
      performClick()
      onDayClickListener?.invoke(day, anchor)
      accessibility.sendEventForVirtualView(id, AccessibilityEvent.TYPE_VIEW_CLICKED)
      return true
    }

    init {
      ViewCompat.setAccessibilityDelegate(this, accessibility)
      setInteractive(false)
      val hPadding = 12.dp
      val vPadding = 12.dp
      setPadding(hPadding, vPadding, hPadding, vPadding)
      val surfaceHigh = context.getColorByAttr(MaterialR.attr.colorSurfaceContainerHigh)
      background = MaterialShapeDrawable(
        ShapeAppearanceModel.builder()
          .setAllCorners(SuperEllipseCornerTreatment(22.dp.toFloat()))
          .build()
      ).apply {
        fillColor = ColorStateList.valueOf(surfaceHigh)
      }
    }

    private fun setInteractive(ready: Boolean) {
      isEnabled = ready
      isFocusableInTouchMode = ready
      isFocusable = ready
      isClickable = ready
      importantForAccessibility = if (ready) IMPORTANT_FOR_ACCESSIBILITY_YES else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    fun setData(data: SnapshotContributionData?, selected: LocalDate?) {
      if (this.data === data && selectedDate == selected) return
      val previousColumns = columnCount()
      if (data == null) {
        finishReveal()
      } else if (this.data == null) {
        revealPending = true
      }
      this.data = data
      setInteractive(data != null && dayCount() > 0)
      this.selectedDate = selected
      accessibility.invalidateRoot()
      if (previousColumns != columnCount()) requestLayout()
      invalidate()
    }

    fun setSelectedDate(date: LocalDate) {
      if (selectedDate != date) {
        selectedDate = date
        accessibility.invalidateRoot()
        invalidate()
      }
    }

    fun animateSnapshotHighlight(timestamp: Long) {
      highlightAnimator?.cancel()
      animatingSnapshotTimestamp = timestamp
      highlightProgress = 0f

      val k0 = Keyframe.ofFloat(0f, 0f)
      val k1 = Keyframe.ofFloat(0.2f, 1f).apply {
        interpolator = DecelerateInterpolator()
      }
      val k2 = Keyframe.ofFloat(0.65f, 1f)
      val k3 = Keyframe.ofFloat(1f, 0f).apply {
        interpolator = AccelerateDecelerateInterpolator()
      }
      val pvh = PropertyValuesHolder.ofKeyframe("progress", k0, k1, k2, k3)

      highlightAnimator = ValueAnimator.ofPropertyValuesHolder(pvh).apply {
        duration = 1000L
        addUpdateListener { animator ->
          highlightProgress = animator.getAnimatedValue("progress") as Float
          invalidate()
        }
        doOnEnd {
          animatingSnapshotTimestamp = null
          highlightProgress = 0f
          invalidate()
        }
        start()
      }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
      val width = MeasureSpec.getSize(widthMeasureSpec)
      val tileSize = tileSize(width)
      val calculatedHeight = (paddingTop + paddingBottom + 7 * tileSize + 6 * tileGap).toInt()
      setMeasuredDimension(width, calculatedHeight)
    }

    override fun onDraw(canvas: Canvas) {
      super.onDraw(canvas)
      val contribData = data
      val cols = columnCount()
      if (cols <= 0) return
      if (revealPending) {
        revealPending = false
        if (ValueAnimator.areAnimatorsEnabled()) {
          revealProgress = 0f
          revealAnimator.start()
        }
      }
      val tileSize = tileSize()
      val step = tileSize + tileGap

      val primaryColor = context.getColorByAttr(AppCompatR.attr.colorPrimary)
      val emptyColor = ColorUtils.setAlphaComponent(
        context.getColorByAttr(MaterialR.attr.colorOnSurface),
        20
      )

      for (col in 0 until cols) {
        for (row in 0..6) {
          val dayOffset = col * 7 + row
          val date = contribData?.startDate?.plus(dayOffset, DateTimeUnit.DAY)

          val left = paddingStart + col * step
          val top = paddingTop + row * step
          val right = left + tileSize
          val bottom = top + tileSize
          tileRect.set(left, top, right, bottom)

          // Determine corner radii based on position in grid
          val tl = if (col == 0 && row == 0) largeCornerRadius else defaultTileRadius
          val bl = if (col == 0 && row == 6) largeCornerRadius else defaultTileRadius
          val tr = if (col == cols - 1 && row == 0) largeCornerRadius else defaultTileRadius
          val br = if (col == cols - 1 && row == 6) largeCornerRadius else defaultTileRadius

          radiiArray[0] = tl
          radiiArray[1] = tl
          radiiArray[2] = tr
          radiiArray[3] = tr
          radiiArray[4] = br
          radiiArray[5] = br
          radiiArray[6] = bl
          radiiArray[7] = bl

          tilePath.reset()
          tilePath.addRoundRect(tileRect, radiiArray, Path.Direction.CW)

          if (contribData == null || date == null || date > contribData.endDate) {
            // Loading cells and future dates use the neutral tile.
            tilePaint.color = emptyColor
            canvas.drawPath(tilePath, tilePaint)
            continue
          }

          val dayContribution = contribData.days[date]
          val snapshotColor = dayContribution?.snapshotColor
          val count = dayContribution?.updateCount ?: 0
          val isSnapshotDay = dayContribution?.isSnapshotDay == true

          val fillColor = when {
            snapshotColor != null -> {
              if (isSnapshotDay) {
                snapshotColor
              } else {
                when {
                  count == 0 -> ColorUtils.setAlphaComponent(snapshotColor, 38)
                  count in 1..2 -> ColorUtils.setAlphaComponent(snapshotColor, 95)
                  count in 3..5 -> ColorUtils.setAlphaComponent(snapshotColor, 155)
                  count in 6..9 -> ColorUtils.setAlphaComponent(snapshotColor, 210)
                  else -> ColorUtils.setAlphaComponent(snapshotColor, 245)
                }
              }
            }

            else -> emptyColor
          }

          val isAnimating = dayContribution?.snapshotTimestamp == animatingSnapshotTimestamp && highlightProgress > 0f

          val finalFillColor = if (isAnimating) {
            val baseAlpha = Color.alpha(fillColor)
            val boostedAlpha = (baseAlpha + (255 - baseAlpha) * 0.6f * highlightProgress).toInt().coerceIn(0, 255)
            val boostedColor = ColorUtils.setAlphaComponent(fillColor, boostedAlpha)
            ColorUtils.blendARGB(boostedColor, Color.WHITE, 0.4f * highlightProgress)
          } else {
            fillColor
          }

          // Sweep from the oldest week to the newest, with a slight offset down each column.
          val reveal = if (revealProgress < 1f) {
            val delay = (col + row / 7f) / cols * 0.35f
            val t = ((revealProgress - delay) / 0.65f).coerceIn(0f, 1f)
            t * t * (3f - 2f * t)
          } else {
            1f
          }
          tilePaint.color = if (reveal < 1f) ColorUtils.blendARGB(emptyColor, finalFillColor, reveal) else finalFillColor
          canvas.drawPath(tilePath, tilePaint)

          // Draw snapshot day centered dot
          if (isSnapshotDay) {
            val dotRadius = (tileSize * 0.16f).coerceIn(1.5.dp.toFloat(), 3.5.dp.toFloat())
            val dotCenterX = left + tileSize / 2f
            val dotCenterY = top + tileSize / 2f
            dotPaint.color = if (ColorUtils.calculateLuminance(finalFillColor) < 0.5) Color.WHITE else Color.BLACK
            dotPaint.alpha = (255 * reveal).toInt()
            canvas.drawCircle(dotCenterX, dotCenterY, dotRadius, dotPaint)
          }

          // Draw selection outline
          if (date == selectedDate || dayOffset == accessibility.keyboardFocusedVirtualViewId) {
            strokePaint.color = primaryColor
            strokePath.reset()
            strokePath.addRoundRect(tileRect, radiiArray, Path.Direction.CW)
            canvas.drawPath(strokePath, strokePaint)
          }
        }
      }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
      if (!isEnabled) return false
      val handled = gestureDetector.onTouchEvent(event)
      return handled || super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
      super.performClick()
      return true
    }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean = accessibility.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

    override fun dispatchKeyEvent(event: KeyEvent): Boolean = accessibility.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
      super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
      accessibility.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
    }

    private fun finishReveal() {
      revealPending = false
      revealAnimator.cancel()
      revealProgress = 1f
    }

    override fun onDetachedFromWindow() {
      finishReveal()
      highlightAnimator?.cancel()
      highlightAnimator = null
      super.onDetachedFromWindow()
    }
  }
}
