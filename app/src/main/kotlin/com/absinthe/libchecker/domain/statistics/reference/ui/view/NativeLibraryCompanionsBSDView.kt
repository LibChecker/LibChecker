package com.absinthe.libchecker.domain.statistics.reference.ui.view

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Parcelable
import android.text.Layout
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.annotation.StringRes
import androidx.appcompat.widget.AppCompatImageButton
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.RecyclerView
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.app.list.model.AppListEntry
import com.absinthe.libchecker.domain.statistics.reference.model.NativeLibraryCompanion
import com.absinthe.libchecker.domain.statistics.reference.presentation.NativeLibraryCompanionsViewModel.AppGroups
import com.absinthe.libchecker.domain.statistics.reference.presentation.NativeLibraryCompanionsViewModel.Group
import com.absinthe.libchecker.domain.statistics.reference.presentation.NativeLibraryCompanionsViewModel.State
import com.absinthe.libchecker.ui.adapter.AppAdapter
import com.absinthe.libchecker.ui.adapter.BindOnlyAdapter
import com.absinthe.libchecker.ui.app.BottomSheetRecyclerView
import com.absinthe.libchecker.utils.extensions.copyToClipboard
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.getResourceIdByAttr
import com.absinthe.libchecker.view.app.BottomSheetScaffoldView
import com.absinthe.libchecker.view.app.DotLoadingView
import com.google.android.material.R as MaterialR
import com.google.android.material.color.MaterialColors
import com.google.android.material.motion.MotionUtils
import java.text.NumberFormat

class NativeLibraryCompanionsBSDView(context: Context) : BottomSheetScaffoldView(context) {
  private val backButton = AppCompatImageButton(context).apply {
    setImageResource(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
    setBackgroundResource(R.drawable.ripple_chart_statistic_action_48dp)
    contentDescription = context.getString(R.string.bundle_navigate_up, context.getString(R.string.lib_reference_companions))
    isVisible = false
  }
  private val transitionDuration = MotionUtils.resolveThemeDuration(context, MaterialR.attr.motionDurationMedium2, 300).toLong()
  private val heightAnimator = ValueAnimator().apply {
    duration = transitionDuration
    interpolator = FastOutSlowInInterpolator()
    addUpdateListener { requestLayout() }
  }
  private var targetHeight = 0
  private val loading = DotLoadingView(context).apply {
    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 200.dp)
  }
  private val list = BottomSheetRecyclerView(context).apply {
    configureVerticalList()
    itemAnimator = null
    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    setPadding(0, 0, 0, 16.dp)
  }
  private var detail = false

  init {
    setPadding(0, 16.dp, 0, 0)
    header.title.apply {
      gravity = Gravity.CENTER
      minimumHeight = 48.dp
      setPaddingRelative(56.dp, paddingTop, 56.dp, 0)
      setSingleLine()
      ellipsize = TextUtils.TruncateAt.MIDDLE
    }
    removeView(header)
    addView(
      FrameLayout(context).apply {
        addView(header, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(backButton, FrameLayout.LayoutParams(48.dp, 48.dp, Gravity.START or Gravity.BOTTOM).apply { marginStart = 8.dp })
      },
      LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    )
    addView(loading)
    addView(list)
  }

  fun position(): Parcelable? = if (list.isVisible) list.layoutManager?.onSaveInstanceState() else null

  // Animate the actual sheet bounds. Changing only peekHeight lets a shorter
  // adapter shrink the window immediately, before the first animation frame.
  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    val natural = measuredHeight
    if (!isLaidOut || measuredWidth != width || MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY || !ValueAnimator.areAnimatorsEnabled()) {
      heightAnimator.cancel()
      targetHeight = natural
      return
    }
    if (natural != targetHeight) {
      heightAnimator.cancel()
      targetHeight = natural
      if (height != natural) {
        heightAnimator.setIntValues(height, natural)
        heightAnimator.start()
      }
    }
    if (heightAnimator.isRunning) {
      // Keep the RecyclerView at its destination size so restored rows do not reflow.
      setMeasuredDimension(measuredWidth, resolveSize(heightAnimator.animatedValue as Int, heightMeasureSpec))
    }
  }

  override fun onDetachedFromWindow() {
    heightAnimator.cancel()
    list.animate().cancel()
    super.onDetachedFromWindow()
  }

  private fun page(title: String, identifier: String, back: (() -> Unit)? = null) {
    header.title.text = title
    header.title.setOnLongClickListener {
      context.copyToClipboard(identifier)
      true
    }
    backButton.isVisible = back != null
    backButton.setOnClickListener { back?.invoke() }
    if (detail == (back != null)) return
    detail = back != null
    list.animate().cancel()
    if (!isLaidOut || !ValueAnimator.areAnimatorsEnabled()) {
      list.translationX = 0f
      list.alpha = 1f
      return
    }
    val direction = if (detail != (layoutDirection == LAYOUT_DIRECTION_RTL)) 1 else -1
    list.translationX = direction * 24.dp.toFloat()
    list.alpha = 0.25f
    list.animate().translationX(0f).alpha(1f)
      .setInterpolator(heightAnimator.interpolator)
      .setDuration(transitionDuration).start()
  }

  fun progress(library: String, percent: Int) {
    page(context.getString(R.string.lib_reference_companions), library)
    loading.isVisible = true
    list.isVisible = false
    loading.setProgress(percent)
  }

  fun failed(library: String, retry: () -> Unit) {
    page(context.getString(R.string.lib_reference_companions), library)
    show(
      ConcatAdapter().apply {
        textRow(context.getString(R.string.package_list_load_failed))
        textRow(context.getString(R.string.lib_reference_companions_retry), action = retry)
      }
    )
  }

  internal fun overview(
    library: String,
    state: State.Ready,
    position: Parcelable?,
    showFailures: Boolean,
    toggleFailures: () -> Unit,
    retry: () -> Unit,
    toggleSingles: () -> Unit,
    select: (NativeLibraryCompanion) -> Unit
  ) {
    page(context.getString(R.string.lib_reference_companions), library)
    val result = state.result
    val content = ConcatAdapter()
    val numbers = NumberFormat.getIntegerInstance(resources.configuration.locales[0])
    fun count(@StringRes label: Int, value: Int) = "${context.getString(label)} ${numbers.format(value)}"
    val summary = buildList {
      add(count(R.string.lib_reference_companions_with, result.libraryAppCount))
      add(count(R.string.lib_reference_companions_without, result.otherAppCount))
      if (result.unknownCount > 0) add(count(R.string.unknown, result.unknownCount))
    }.joinToString(" · ")
    val noticeAdapter = BindOnlyAdapter({ ComparisonNotice(it, library) }) { text: String -> summaryText.text = text }
    noticeAdapter.setList(listOf(summary))
    content.addAdapter(noticeAdapter)
    if (result.unreadable.isNotEmpty()) {
      val excluded = result.unreadable.values.flatten().toSet().size
      val action = if (showFailures) R.string.library_insight_hide_details else R.string.library_insight_show_details
      content.textRow("${count(R.string.cannot_read, excluded)} · ${context.getString(action)}", showFailures, toggleFailures)
      if (showFailures) {
        for ((type, packages) in result.unreadable) {
          content.textRow(context.getString(categoryTitle(type)))
          content.names(packages.sorted())
        }
        content.textRow(context.getString(R.string.lib_reference_companions_retry), action = retry)
      }
    }
    if (state.companions.isEmpty() && result.singles.isEmpty()) {
      content.textRow(context.getString(R.string.chart_no_data))
    }
    fun rows(items: List<NativeLibraryCompanion>) {
      if (items.isEmpty()) return
      val adapter = BindOnlyAdapter(::NativeLibraryCompanionItemView) { item: NativeLibraryCompanion ->
        bind(item)
        setOnClickListener { select(item) }
      }
      adapter.setList(items)
      content.addAdapter(adapter)
    }
    rows(state.companions)
    if (result.singles.isNotEmpty()) {
      content.textRow(context.getString(R.string.lib_reference_companions_singles, result.singles.size), state.singles != null, toggleSingles)
      state.singles?.let(::rows)
    }
    show(content, position)
  }

  internal fun apps(
    item: NativeLibraryCompanion,
    groups: AppGroups,
    collapsed: MutableSet<Int>,
    position: Parcelable?,
    back: () -> Unit,
    open: (AppListEntry, Boolean) -> Unit
  ) {
    page(item.rule?.label ?: item.name.substringAfterLast('.'), item.name, back)
    val content = ConcatAdapter()
    val noticeAdapter = BindOnlyAdapter({ ComparisonNotice(it, item.name) }) { component: NativeLibraryCompanion -> bindComponent(component) }
    noticeAdapter.setList(listOf(item))
    content.addAdapter(noticeAdapter)
    fun group(title: Int, group: Group, hasComponent: Boolean) {
      val section = ConcatAdapter()
      val rows = ConcatAdapter()
      if (group.items.isNotEmpty()) {
        val adapter = AppAdapter(AppAdapter.CardMode.TRANSPARENT)
        adapter.bind(groups.rows)
        adapter.setList(group.items)
        adapter.setOnItemClickListener { _, _, index -> open(adapter.getItem(index), hasComponent) }
        rows.addAdapter(adapter)
      }
      rows.names(group.missing.map { "$it · ${context.getString(R.string.cannot_read)}" })
      val heading = BindOnlyAdapter(::CompanionGroupHeader) { id: Int ->
        bind(id, group.size, id !in collapsed) { expand ->
          if (expand) {
            collapsed.remove(id)
            section.addAdapter(rows)
          } else {
            collapsed.add(id)
            section.removeAdapter(rows)
          }
        }
      }
      heading.setList(listOf(title))
      section.addAdapter(heading)
      if (group.size > 0 && title !in collapsed) section.addAdapter(rows)
      content.addAdapter(section)
    }
    group(R.string.lib_reference_companions_library_only, groups.libraryOnly, false)
    group(R.string.lib_reference_companions_component_only, groups.componentOnly, true)
    group(R.string.lib_reference_companions_both, groups.withBoth, true)
    show(content, position)
  }

  private fun show(content: ConcatAdapter, position: Parcelable? = null) {
    loading.isVisible = false
    list.isVisible = true
    list.adapter = content
    if (position == null) list.scrollToPosition(0) else list.layoutManager?.onRestoreInstanceState(position)
  }

  private fun ConcatAdapter.names(names: List<String>) {
    if (names.isEmpty()) return
    val adapter = BindOnlyAdapter(::Line) { name: String -> bind(name) }
    adapter.setList(names)
    addAdapter(adapter)
  }

  private fun ConcatAdapter.textRow(text: String, expanded: Boolean? = null, action: (() -> Unit)? = null) {
    val row = BindOnlyAdapter(::Line) { value: String -> bind(value, expanded, action) }
    row.setList(listOf(text))
    addAdapter(row)
  }

  private class ComparisonNotice(context: Context, name: String) : LinearLayout(context) {
    private val accent = context.getColorByAttr(androidx.appcompat.R.attr.colorPrimary)
    private val iconSize = 20.dp
    private val iconGap = 10.dp
    private val shares by lazy { ComponentSharesView(context).also { addView(it) } }
    val summaryText by lazy {
      val textInset = iconSize + iconGap
      val summary = AppCompatTextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(context.getColorByAttr(MaterialR.attr.colorOnSurface))
        setPaddingRelative(textInset, 4.dp, 0, 0)
      }
      addView(summary)
      addView(
        AppCompatTextView(context).apply {
          setText(R.string.lib_reference_companions_note)
          setTextColor(context.getColorByAttr(MaterialR.attr.colorOnSurfaceVariant))
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
          setPaddingRelative(textInset, 4.dp, 0, 0)
        }
      )
      summary
    }

    init {
      layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
        setMargins(20.dp, 8.dp, 20.dp, 8.dp)
      }
      orientation = VERTICAL
      setPaddingRelative(14.dp, 12.dp, 14.dp, 12.dp)
      background = GradientDrawable().apply {
        cornerRadius = 16.dp.toFloat()
        setColor(MaterialColors.layer(context.getColorByAttr(MaterialR.attr.colorSurface), accent, 0.1f))
      }
      ViewCompat.setScreenReaderFocusable(this, true)
      setOnLongClickListener {
        context.copyToClipboard(name)
        true
      }
      addView(
        AppCompatTextView(context).apply {
          // Prefer breaks at identifier boundaries; copying always uses the original name.
          val separator = if (name.endsWith(".so")) "_" else "."
          text = name.replace(separator, "$separator\u200B")
          contentDescription = name
          breakStrategy = Layout.BREAK_STRATEGY_BALANCED
          setTextAppearance(R.style.TextView_SansSerifMedium)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
          setTextColor(accent)
          compoundDrawablePadding = iconGap
          val icon = context.getDrawable(R.drawable.ic_app_information)?.mutate()?.apply {
            setTint(accent)
            setBounds(0, 0, iconSize, iconSize)
          }
          setCompoundDrawablesRelative(icon, null, null, null)
        }
      )
    }

    fun bindComponent(item: NativeLibraryCompanion) {
      shares.bind(item)
      contentDescription = listOf(item.name, item.counts(context)).joinToString()
    }
  }

  private class Line(context: Context) : AppCompatTextView(context) {
    init {
      layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
      gravity = Gravity.CENTER_VERTICAL
      setPaddingRelative(20.dp, 8.dp, 20.dp, 8.dp)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
    }

    fun bind(value: String, expanded: Boolean? = null, action: (() -> Unit)? = null) {
      text = value
      setTextColor(context.getColorByAttr(if (action == null) MaterialR.attr.colorOnSurfaceVariant else androidx.appcompat.R.attr.colorPrimary))
      if (action == null) return
      minimumHeight = 48.dp
      setBackgroundResource(context.getResourceIdByAttr(android.R.attr.selectableItemBackground))
      setOnClickListener { action() }
      if (expanded != null) {
        ViewCompat.setAccessibilityHeading(this, true)
        ViewCompat.setStateDescription(this, context.getString(if (expanded) R.string.a11y_state_expanded else R.string.a11y_state_collapsed))
        val arrow = android.graphics.drawable.RotateDrawable().apply {
          drawable = context.getDrawable(R.drawable.ic_arrow_drop_down)
          fromDegrees = 0f
          toDegrees = 180f
          level = if (expanded) 10000 else 0
        }
        setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, arrow, null)
      }
    }
  }
}
