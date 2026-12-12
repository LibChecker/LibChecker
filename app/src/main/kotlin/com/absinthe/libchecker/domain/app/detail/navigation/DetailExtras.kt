package com.absinthe.libchecker.domain.app.detail.navigation

import android.content.Intent
import com.absinthe.libchecker.domain.app.detail.model.DetailExtraBean

const val EXTRA_PACKAGE_NAME = Intent.EXTRA_PACKAGE_NAME
internal const val EXTRA_REFERENCE_ORIGIN = "EXTRA_REFERENCE_ORIGIN"
const val EXTRA_LC_ITEM = "EXTRA_LC_ITEM"
const val EXTRA_TEXT = "text"

// Task intents outlive the installation and its R8 class names.
private const val VARIANT = "detail_variant"

internal fun Intent.putDetailExtra(extra: DetailExtraBean?) = apply {
  if (extra != null) {
    putExtra(VARIANT, extra.variant)
  }
}

internal fun Intent.detailExtra(): DetailExtraBean? {
  if (!hasExtra(VARIANT)) return null
  return DetailExtraBean(getShortExtra(VARIANT, 0))
}
