package com.absinthe.libchecker.ui.preference.view

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout
import com.absinthe.libchecker.view.app.createCompatibleSwitch
import com.google.android.material.materialswitch.MaterialSwitch

class PreferenceSwitchView internal constructor(
  context: Context,
  attrs: AttributeSet?,
  material: (Context) -> MaterialSwitch
) : FrameLayout(context, attrs) {
  constructor(context: Context, attrs: AttributeSet) : this(context, attrs, ::MaterialSwitch)

  init {
    val widget = createCompatibleSwitch(context, material)
    widget.id = androidx.preference.R.id.switchWidget
    widget.background = null
    widget.isClickable = false
    widget.isFocusable = false
    widget.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    addView(widget, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
  }
}
