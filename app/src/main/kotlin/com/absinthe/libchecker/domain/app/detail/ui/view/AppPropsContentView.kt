package com.absinthe.libchecker.domain.app.detail.ui.view

import android.content.Context
import android.os.Parcelable
import android.text.Spannable
import android.text.SpannableString
import android.text.style.UnderlineSpan
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import androidx.appcompat.widget.AppCompatTextView
import com.absinthe.libchecker.R
import com.absinthe.libchecker.constant.URLManager
import com.absinthe.libchecker.domain.app.detail.model.AppPropItem
import com.absinthe.libchecker.domain.app.detail.ui.adapter.AppPropsAdapter
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.getDrawable
import com.absinthe.libchecker.utils.extensions.openUrlInBrowser
import com.absinthe.libchecker.view.span.CenterAlignImageSpan

internal class AppPropsContentView(
  context: Context,
  onResourceClick: (AppPropItem) -> Unit
) : AppInformationListView(context) {
  data class ReadingState(val items: List<AppPropItem>, val scroll: Parcelable?, val viewport: Int)

  private val rows = AppPropsAdapter(onResourceClick)
  private val viewport get() = height - paddingTop - paddingBottom
  private var savedAnchor: ReadingState? = null
  private var lastViewport = 0

  private val tipView = AppCompatTextView(context).apply {
    layoutParams = LayoutParams(MATCH_PARENT, WRAP_CONTENT)
    gravity = Gravity.CENTER
    minHeight = 48.dp
    setPadding(0, 0, 0, 6.dp)
    val tip = context.getString(R.string.lib_detail_app_props_tip)
    contentDescription = tip
    text = R.drawable.ic_open_in_new.getDrawable(context)?.let {
      it.setBounds(0, 0, it.intrinsicWidth, it.intrinsicHeight)
      val span = CenterAlignImageSpan(it)
      val spannableString = SpannableString("$tip \uFFFC")
      spannableString.setSpan(span, tip.length + 1, spannableString.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
      spannableString.setSpan(UnderlineSpan(), 0, tip.length, Spannable.SPAN_INCLUSIVE_EXCLUSIVE)
      spannableString
    } ?: tip
    setOnClickListener {
      context.openUrlInBrowser(URLManager.ANDROID_DEV_MANIFEST_APPLICATION)
    }
  }

  init {
    rows.addHeaderView(tipView)
    adapter = rows
  }

  fun bind(items: List<AppPropItem>) = rows.setList(items)

  fun restore(state: ReadingState) {
    bind(state.items)
    savedAnchor = state
    layoutManager?.onRestoreInstanceState(state.scroll)
  }

  fun saveReadingState() = savedAnchor ?: ReadingState(rows.data.toList(), layoutManager?.onSaveInstanceState(), viewport)

  override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
    super.onLayout(changed, l, t, r, b)
    if (viewport != lastViewport) {
      lastViewport = viewport
      // The transition can temporarily fit more rows and clamp an anchor near the end.
      val anchor = savedAnchor
      if (anchor != null && anchor.viewport == viewport) layoutManager?.onRestoreInstanceState(anchor.scroll)
    }
  }

  override fun onScrolled(dx: Int, dy: Int) {
    super.onScrolled(dx, dy)
    if (dy != 0) savedAnchor = null
  }

  fun updateItem(item: AppPropItem) {
    savedAnchor = null
    rows.replace(item)
  }
}
