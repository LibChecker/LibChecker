package com.absinthe.libchecker.domain.app.detail.ui.view

import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckedTextView
import androidx.appcompat.widget.ListPopupWindow
import com.absinthe.libchecker.R
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.getColorStateListByAttr
import com.absinthe.libchecker.view.drawable.G2PillDrawable
import com.google.android.material.R as MaterialR

internal class AppInformationSectionMenu(
  private val anchor: View,
  sectionIcons: Map<Int, Int>,
  onSelect: (Int) -> Unit
) : ListPopupWindow(ContextThemeWrapper(anchor.context, R.style.App_ThemeOverlay_SectionMenu)) {
  var selectedSection = R.string.lib_detail_app_props_title
    set(value) {
      if (field == value) return
      field = value
      if (isShowing) options.notifyDataSetChanged()
    }
  private val options = object : ArrayAdapter<Int>(anchor.context, R.layout.item_app_information_section, sectionIcons.keys.filterNot { it == R.string.string_bundled_fonts }) {
    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
      val row = super.getView(position, convertView, parent) as CheckedTextView
      val section = requireNotNull(getItem(position))
      val checked = section == selectedSection
      val color = context.getColorByAttr(if (checked) MaterialR.attr.colorOnSecondaryContainer else MaterialR.attr.colorOnSurface)
      val icon = requireNotNull(context.getDrawable(sectionIcons.getValue(section))).mutate()
      val check = requireNotNull(context.getDrawable(R.drawable.ic_check)).mutate()
      icon.setTint(color)
      // Reserve the checkmark column for every option so the popup width is stable across sections.
      check.setTint(if (checked) color else Color.TRANSPARENT)
      row.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, check, null)
      row.setText(section)
      row.setTextColor(color)
      row.isChecked = checked
      row.background = if (checked) G2PillDrawable(context.getColorByAttr(MaterialR.attr.colorSecondaryContainer)) else null
      return row
    }
  }

  init {
    anchorView = anchor
    isModal = true
    inputMethodMode = INPUT_METHOD_NOT_NEEDED
    verticalOffset = 4.dp
    setDropDownGravity(Gravity.START)
    setBackgroundDrawable(anchor.context.getDrawable(R.drawable.bg_app_information_menu))
    setListSelector(RippleDrawable(anchor.context.getColorStateListByAttr(androidx.appcompat.R.attr.colorControlHighlight), null, G2PillDrawable(Color.WHITE)))
    setAdapter(options)
    setOnItemClickListener { _, _, position, _ ->
      dismiss()
      onSelect(requireNotNull(options.getItem(position)))
    }
  }

  fun setBundledFontsAvailable(available: Boolean, sheetWidth: Int) {
    val fonts = R.string.string_bundled_fonts
    if (available == (options.getPosition(fonts) >= 0)) return
    options.setNotifyOnChange(false)
    if (available) options.add(fonts) else options.remove(fonts)
    if (isShowing) measurePopupWidth(sheetWidth)
    options.notifyDataSetChanged()
  }

  fun showCentered(sheetWidth: Int) {
    measurePopupWidth(sheetWidth)
    show()
  }

  private fun measurePopupWidth(sheetWidth: Int) {
    val parent = anchor.parent as ViewGroup
    val naturalWidth = (0 until options.count).maxOf { position ->
      val row = options.getView(position, null, parent)
      // A detached row cannot inherit direction yet, so its start and end icons would be omitted from measurement.
      row.layoutDirection = anchor.layoutDirection
      row.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
      row.measuredWidth
    }
    setContentWidth(naturalWidth)
    width = width.coerceAtMost(sheetWidth)
    val centeredOffset = (anchor.width - width) / 2
    horizontalOffset = if (anchor.layoutDirection == View.LAYOUT_DIRECTION_RTL) -centeredOffset else centeredOffset
  }
}
