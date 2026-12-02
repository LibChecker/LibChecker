package com.absinthe.libchecker.domain.app.detail.ui

import android.graphics.Bitmap
import android.graphics.drawable.RippleDrawable
import android.os.Parcelable
import android.view.View
import android.widget.Button
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.absinthe.libchecker.R
import com.absinthe.libchecker.databinding.LayoutBundleUpButtonBinding
import com.absinthe.libchecker.utils.extensions.dpToDimensionPixelSize
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.getColorStateListByAttr
import com.absinthe.libchecker.view.drawable.G2PillDrawable
import com.google.android.material.R as MaterialR
import java.io.File
import kotlinx.parcelize.Parcelize

internal data class AppBundleOwner(val packageName: String, val label: String, val icon: Bitmap?)

@Parcelize
internal data class BundleMemberSelection(val path: String, val ownerName: String, val ownerIcon: Bitmap?) : Parcelable {
  companion object {
    private const val THUMBNAIL_SIZE = 64

    fun from(file: File, owner: AppBundleOwner): BundleMemberSelection {
      val thumbnail = owner.icon?.let { icon ->
        val longest = maxOf(icon.width, icon.height)
        if (longest <= THUMBNAIL_SIZE) {
          icon
        } else {
          val width = (icon.width.toLong() * THUMBNAIL_SIZE / longest).toInt().coerceAtLeast(1)
          val height = (icon.height.toLong() * THUMBNAIL_SIZE / longest).toInt().coerceAtLeast(1)
          Bitmap.createScaledBitmap(icon, width, height, true)
        }
      }
      return BundleMemberSelection(file.absolutePath, owner.label.ifBlank { owner.packageName }, thumbnail)
    }
  }
}

internal fun AppCompatActivity.bindBundleUpButton(
  button: LayoutBundleUpButtonBinding,
  ownerName: String,
  ownerIcon: Bitmap?,
  splitName: String,
  onNavigateUp: () -> Unit
) {
  supportActionBar?.setDisplayHomeAsUpEnabled(false)
  supportActionBar?.setDisplayShowTitleEnabled(false)
  button.bundleUpLabel.text = ownerName
  button.bundleUpSplitLabel.text = splitName
  if (ownerIcon == null) {
    button.bundleUpIcon.setImageResource(R.drawable.ic_icon_blueprint)
  } else {
    button.bundleUpIcon.setImageBitmap(ownerIcon)
  }
  button.root.apply {
    val pill = G2PillDrawable(context.getColorByAttr(MaterialR.attr.colorSurfaceContainerHigh))
    background = RippleDrawable(context.getColorStateListByAttr(androidx.appcompat.R.attr.colorControlHighlight), pill, null).apply {
      val inset = context.dpToDimensionPixelSize(4)
      setLayerInset(0, 0, inset, 0, inset)
    }
    contentDescription = getString(R.string.bundle_navigate_up, ownerName)
    ViewCompat.setAccessibilityDelegate(
      this,
      object : AccessibilityDelegateCompat() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
          super.onInitializeAccessibilityNodeInfo(host, info)
          info.className = Button::class.java.name
        }
      }
    )
    button.bundleUpLabels.onSplitVisibilityChanged = { visible ->
      ViewCompat.setStateDescription(this, if (visible) splitName else null)
    }
    setOnClickListener { onNavigateUp() }
  }
}
