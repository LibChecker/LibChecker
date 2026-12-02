package com.absinthe.libchecker.domain.about.ui.view

import android.content.Context
import android.view.ViewGroup
import androidx.appcompat.widget.AppCompatImageView
import coil3.imageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.target
import coil3.request.transformations
import coil3.transform.CircleCropTransformation
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.about.model.DeveloperInfo
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.getColorStateListByAttr
import com.absinthe.libchecker.utils.extensions.getDimensionPixelSize
import com.absinthe.libchecker.utils.extensions.getResourceIdByAttr
import com.absinthe.libchecker.utils.extensions.setSmoothRoundCorner
import com.absinthe.libchecker.view.app.TextColumnRowView
import com.google.android.material.card.MaterialCardView

class DeveloperItemView(context: Context) : MaterialCardView(context) {

  private val row = DeveloperRow(context).apply {
    val padding = context.getDimensionPixelSize(R.dimen.main_card_padding)
    setPadding(padding, padding, padding, padding)
  }

  init {
    setSmoothRoundCorner(16.dp)
    strokeColor = context.getColorByAttr(com.google.android.material.R.attr.colorOutlineVariant)
    setCardBackgroundColor(context.getColorStateListByAttr(com.google.android.material.R.attr.colorSurfaceContainerHigh))
    addView(row)
  }

  fun bind(item: DeveloperInfo, onClick: () -> Unit) {
    context.imageLoader.enqueue(developerAvatarRequest(context, item.avatarUrl).target(row.icon).build())
    row.name.text = item.name
    row.description.text = item.desc
    contentDescription = listOf(item.name, item.desc).joinToString()
    setOnClickListener { onClick() }
  }

  private class DeveloperRow(context: Context) : TextColumnRowView(context) {
    val icon = AppCompatImageView(context).apply {
      id = android.R.id.icon
      val size = context.getDimensionPixelSize(R.dimen.app_icon_size)
      layoutParams = ViewGroup.LayoutParams(size, size)
      importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    val name = addTextLine {
      setTextAppearance(context.getResourceIdByAttr(com.google.android.material.R.attr.textAppearanceTitleMedium))
    }
    val description = addTextLine {
      setTextAppearance(context.getResourceIdByAttr(com.google.android.material.R.attr.textAppearanceTitleSmall))
    }

    init {
      setLeadingView(icon)
    }
  }
}

internal fun developerAvatarRequest(context: Context, url: String): ImageRequest.Builder {
  val key = "developer_avatar:$url"
  return ImageRequest.Builder(context)
    .data(url)
    .memoryCacheKey(key)
    .diskCacheKey(key)
    .placeholderMemoryCacheKey(key)
    // Show the last avatar while the HTTP cache checks freshness.
    .memoryCachePolicy(CachePolicy.WRITE_ONLY)
    .transformations(CircleCropTransformation())
}
