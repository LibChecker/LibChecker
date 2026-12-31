package com.absinthe.libchecker.domain.snapshot.track.ui.adapter

import android.view.ContextThemeWrapper
import android.view.ViewGroup
import coil3.load
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.snapshot.AndroidSnapshotIcon
import com.absinthe.libchecker.domain.snapshot.track.model.TrackedAppListItem
import com.absinthe.libchecker.domain.snapshot.track.ui.view.TrackItemView
import com.absinthe.libchecker.utils.extensions.fullWidthParams
import com.absinthe.libchecker.utils.extensions.getDimensionPixelSize
import com.chad.library.adapter.base.BaseQuickAdapter
import com.chad.library.adapter.base.viewholder.BaseViewHolder

class TrackAdapter(private val onTrackedChanged: (String, Boolean) -> Unit) : BaseQuickAdapter<TrackedAppListItem, BaseViewHolder>(0, TrackListDiff()) {

  override fun onCreateDefViewHolder(parent: ViewGroup, viewType: Int): BaseViewHolder {
    return createBaseViewHolder(
      TrackItemView(ContextThemeWrapper(context, R.style.AppListMaterialCard)).apply {
        layoutParams = fullWidthParams(ViewGroup::MarginLayoutParams).also {
          val margin = context.getDimensionPixelSize(R.dimen.main_card_margin)
          it.setMargins(0, margin, 0, margin)
        }
      }
    )
  }

  override fun convert(holder: BaseViewHolder, item: TrackedAppListItem) {
    (holder.itemView as TrackItemView).container.apply {
      icon.load((item.icon as? AndroidSnapshotIcon)?.packageInfo)
      appName.text = item.label
      packageName.text = item.packageName
      switch.setOnCheckedChangeListener(null)
      if (switch.isChecked != item.switchState) {
        switch.isChecked = item.switchState
        switch.jumpDrawablesToCurrentState()
      }
      switch.setOnCheckedChangeListener { _, checked -> onTrackedChanged(item.packageName, checked) }
      switch.contentDescription = item.description
    }
  }
}
