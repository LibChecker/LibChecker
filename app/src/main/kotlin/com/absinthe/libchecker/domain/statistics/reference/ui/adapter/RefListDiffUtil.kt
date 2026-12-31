package com.absinthe.libchecker.domain.statistics.reference.ui.adapter

import androidx.recyclerview.widget.DiffUtil
import com.absinthe.libchecker.domain.statistics.reference.model.ReferenceRow

class RefListDiffUtil : DiffUtil.ItemCallback<ReferenceRow>() {

  override fun areItemsTheSame(oldItem: ReferenceRow, newItem: ReferenceRow): Boolean {
    return oldItem.libName == newItem.libName && oldItem.type == newItem.type
  }

  override fun areContentsTheSame(oldItem: ReferenceRow, newItem: ReferenceRow): Boolean {
    return oldItem.libName == newItem.libName &&
      oldItem.referredList == newItem.referredList &&
      oldItem.rule == newItem.rule &&
      oldItem.type == newItem.type
  }
}
