package com.absinthe.libchecker.domain.app.detail.presentation

import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.domain.app.detail.action.DetailItemLongClickActions
import com.absinthe.libchecker.domain.app.detail.model.LibStringItem
import com.absinthe.libchecker.domain.app.detail.model.LibStringItemChip

interface DetailDialogActions {
  val analysisId: Long
  fun buildDetailItemLongClickActions(
    item: LibStringItemChip,
    packageName: String,
    @LibType detailType: Int
  ): DetailItemLongClickActions
  fun extractNativeLibrary(item: LibStringItem): Boolean
}
