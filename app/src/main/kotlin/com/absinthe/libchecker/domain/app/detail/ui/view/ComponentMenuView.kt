package com.absinthe.libchecker.domain.app.detail.ui.view

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Typeface
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.appcompat.view.ContextThemeWrapper
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.view.ViewCompat
import androidx.core.view.doOnNextLayout
import androidx.core.view.isInvisible
import androidx.core.widget.NestedScrollView
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.domain.app.detail.model.ComponentMenuState
import com.absinthe.libchecker.domain.app.detail.model.DEMO_PUSH_PROCESS
import com.absinthe.libchecker.domain.app.detail.model.DEMO_SYNC_PROCESS
import com.absinthe.libchecker.domain.app.detail.model.LibStringRenderState
import com.absinthe.libchecker.domain.app.detail.model.ProcessBarItemRenderState
import com.absinthe.libchecker.domain.app.detail.model.sortedForDetail
import com.absinthe.libchecker.domain.app.detail.ui.adapter.LibStringAdapter
import com.absinthe.libchecker.ui.app.MenuOptionItem
import com.absinthe.libchecker.ui.app.MenuOptionItemView
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.getColorStateListByAttr
import com.absinthe.libchecker.utils.extensions.setSmoothRoundCorner
import com.absinthe.libchecker.view.app.BottomSheetScaffoldView
import com.absinthe.libchecker.view.app.CheckableChipView
import com.absinthe.libchecker.view.app.WrappingRowLayout
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.card.MaterialCardView
import kotlin.math.roundToInt

class ComponentMenuView(
  context: Context,
  private val onHeightAnimationChanged: (Boolean) -> Unit
) : BottomSheetScaffoldView(context) {
  private val itemAdapter = LibStringAdapter(type = SERVICE)
  private val componentStyleDemoView = RecyclerView(context).apply {
    setPadding(0, 8.dp, 0, 8.dp)
    overScrollMode = OVER_SCROLL_NEVER
    layoutManager = LinearLayoutManager(context, LinearLayoutManager.VERTICAL, false)
    adapter = itemAdapter
  }

  private val processColors = mapOf(
    DEMO_PUSH_PROCESS to context.getColorByAttr(androidx.appcompat.R.attr.colorPrimary),
    DEMO_SYNC_PROCESS to context.getColorByAttr(com.google.android.material.R.attr.colorTertiary)
  )
  private val processPreview = object : LinearLayout(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
      super.onMeasure(widthMeasureSpec, heightMeasureSpec)
      setMeasuredDimension(measuredWidth, (measuredHeight * alpha).roundToInt())
    }
  }.apply {
    setPadding(8.dp, 8.dp, 8.dp, 0)
    processColors.forEach { (name, color) ->
      addView(
        ProcessBarView.ProcessBarItemView(context).apply {
          bind(ProcessBarItemRenderState(name, color, selected = false))
          isClickable = false
          isFocusable = false
        }
      )
    }
  }

  private var showProcesses = false
  private val processAnimator: ValueAnimator = ValueAnimator().apply {
    duration = 250L
    interpolator = FastOutSlowInInterpolator()
    addUpdateListener { animation ->
      processPreview.alpha = animation.animatedValue as Float
      processPreview.isInvisible = processPreview.alpha == 0f
      processPreview.requestLayout()
      if (animation.animatedFraction == 1f) {
        this@ComponentMenuView.doOnNextLayout {
          if (!animation.isRunning) onHeightAnimationChanged(false)
        }
      }
    }
  }

  private val options = WrappingRowLayout(context)
  private val process = CheckableChipView(context).apply {
    text = context.getString(R.string.detail_show_process_bar)
  }
  private val recognized = sortButton(R.string.detail_sort_recognized)
  private val descending = sortButton(R.string.detail_sort_descending)
  private val sort = MaterialButtonToggleGroup(context).apply {
    isSingleSelection = true
    isSelectionRequired = true
    addView(recognized)
    addView(descending)
  }

  init {
    setPadding(16.dp, 16.dp, 16.dp, 0)
    header.title.text = context.getString(R.string.advanced_menu)
    componentStyleDemoView.isNestedScrollingEnabled = false
    val demo = MaterialCardView(context).apply {
      setSmoothRoundCorner(20.dp)
      strokeColor = context.getColorByAttr(com.google.android.material.R.attr.colorOutlineVariant)
      setCardBackgroundColor(context.getColorStateListByAttr(com.google.android.material.R.attr.colorSurfaceContainerHigh))
      addView(
        LinearLayout(context).apply {
          orientation = VERTICAL
          addView(processPreview)
          addView(componentStyleDemoView)
        }
      )
    }
    val content = LinearLayout(context).apply {
      orientation = VERTICAL
      setPadding(0, 0, 0, 16.dp)
      addView(demo)
      addView(sectionTitle(R.string.detail_component_display), rowParams(12))
      addView(options, rowParams(8))
      addView(sectionTitle(R.string.adv_sort_mode), rowParams(12))
      addView(
        HorizontalScrollView(context).apply {
          isHorizontalScrollBarEnabled = false
          addView(sort)
        },
        rowParams(8)
      )
      addView(sectionTitle(R.string.menu_process), rowParams(12))
      addView(process, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = 12.dp })
    }
    addContentView(
      NestedScrollView(context).apply {
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        addView(content)
      }
    )
  }

  private fun rowParams(top: Int) = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
    topMargin = top.dp
  }

  private fun sectionTitle(label: Int) = AppCompatTextView(context).apply {
    setTypeface(null, Typeface.BOLD)
    setText(label)
    ViewCompat.setAccessibilityHeading(this, true)
  }

  private fun sortButton(label: Int) = MaterialButton(ContextThemeWrapper(context, R.style.App_Widget_AdvancedMenuToggle)).apply {
    id = generateViewId()
    setText(label)
  }

  fun bind(
    state: ComponentMenuState,
    recognizedFirst: Boolean,
    processEnabled: Boolean,
    onSortChanged: (Boolean) -> Unit,
    onProcessChanged: (Boolean) -> Unit,
    onChanged: (MenuOptionItem, Boolean) -> Unit
  ) {
    sort.clearOnButtonCheckedListeners()
    sort.check(if (recognizedFirst) recognized.id else descending.id)
    sort.addOnButtonCheckedListener { _, id, checked ->
      if (checked) onSortChanged(id == recognized.id)
    }
    process.onCheckedTargetChangeListener = null
    if (process.isChecked != processEnabled) process.isChecked = processEnabled
    process.onCheckedTargetChangeListener = { _, enabled -> onProcessChanged(enabled) }
    bindComponentDemo(state, recognizedFirst, processEnabled)
    state.componentOptions.forEachIndexed { index, item ->
      val row = options.getChildAt(index) as? MenuOptionItemView
        ?: MenuOptionItemView(context, dispatchCheckedChangeImmediately = true).also { options.addView(it) }
      row.bind(item) { onChanged(item, it) }
    }
  }

  private fun updateProcessPreview(enabled: Boolean) {
    val target = if (enabled) 1f else 0f
    if (!isLaidOut) {
      processPreview.alpha = target
      processPreview.isInvisible = !enabled
    } else if (enabled != showProcesses) {
      processAnimator.cancel()
      onHeightAnimationChanged(true)
      processAnimator.setFloatValues(processPreview.alpha, target)
      processAnimator.start()
    }
    showProcesses = enabled
  }

  override fun onDetachedFromWindow() {
    processAnimator.cancel()
    super.onDetachedFromWindow()
  }

  private fun bindComponentDemo(state: ComponentMenuState, recognizedFirst: Boolean, processEnabled: Boolean) {
    updateProcessPreview(processEnabled)
    itemAdapter.setList(state.componentDemoItems.sortedForDetail(SERVICE, recognizedFirst))
    itemAdapter.bind(
      LibStringRenderState(
        itemDisplayOptions = state.itemDisplayOptions,
        colorfulRuleIcon = state.colorfulRuleIcon,
        processMode = processEnabled,
        processColors = processColors
      ),
      refreshItems = true
    )
  }
}
