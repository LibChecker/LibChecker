package com.absinthe.libchecker.domain.app.detail.ui

import android.content.Context
import android.content.pm.PackageInfo
import android.graphics.drawable.Drawable
import android.os.Build
import android.text.Html
import android.text.style.ImageSpan
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout.LayoutParams
import android.widget.ScrollView
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.text.bold
import androidx.core.text.buildSpannedString
import androidx.core.text.inSpans
import androidx.fragment.app.FragmentActivity
import com.absinthe.libchecker.R
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.app.detail.feature.FeatureDialogSpec
import com.absinthe.libchecker.domain.app.detail.feature.FeatureDialogTitleLabel
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_PACKAGE_INFO
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_PACKAGE_NAME
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_PROPS
import com.absinthe.libchecker.domain.app.detail.ui.dialog.AppBundleBottomSheetDialogFragment
import com.absinthe.libchecker.domain.app.detail.ui.dialog.AppBundleSheetPosition
import com.absinthe.libchecker.domain.app.detail.ui.dialog.AppInstallSourceBSDFragment
import com.absinthe.libchecker.domain.app.detail.ui.dialog.AppPropBottomSheetDialogFragment
import com.absinthe.libchecker.ui.base.BaseAlertDialogBuilder
import com.absinthe.libchecker.utils.Telemetry
import com.absinthe.libchecker.utils.UiUtils
import com.absinthe.libchecker.utils.extensions.copyToClipboard
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.openUrlInBrowser
import com.absinthe.libchecker.utils.extensions.putArguments
import com.absinthe.libchecker.utils.toJson
import com.google.android.flexbox.AlignItems
import com.google.android.flexbox.FlexDirection
import com.google.android.flexbox.FlexWrap
import com.google.android.flexbox.FlexboxLayout
import com.google.android.flexbox.JustifyContent
import com.google.android.material.badge.BadgeDrawable
import com.google.android.material.badge.BadgeUtils
import com.google.android.material.badge.ExperimentalBadgeUtils

object FeaturesDialog {

  internal fun showSplitApksDialog(activity: FragmentActivity, source: String?, position: AppBundleSheetPosition? = null) {
    AppBundleBottomSheetDialogFragment.forPosition(position).showForSource(activity, source)
  }

  fun show(context: Context, spec: FeatureDialogSpec) {
    val icon = spec.iconTint?.let {
      UiUtils.changeDrawableColor(context, spec.iconRes, it)
    } ?: requireNotNull(AppCompatResources.getDrawable(context, spec.iconRes))
    val dialog = BaseAlertDialogBuilder(context)
      .setIcon(icon)
      .setTitle(spec.titleRes)
      .setPositiveButton(android.R.string.ok, null)

    val message = buildSpannedString {
      spec.subtitleEntries?.forEach { entry ->
        if (isNotEmpty()) append(", ")
        bold { append(entry.label.resolve(context)) }
        entry.value?.let {
          append(" ")
          append(it)
        }
      }
      spec.messageRes?.let { messageRes ->
        if (isNotEmpty()) append("\n\n")
        append(Html.fromHtml(context.getString(messageRes), Html.FROM_HTML_MODE_COMPACT))
      }
      spec.items?.forEach { item ->
        if (isNotEmpty()) append("\n\n")
        spec.itemIconRes?.let { res ->
          context.getDrawable(res)?.let { itemIcon ->
            itemIcon.setBounds(0, 0, 16.dp, 16.dp)
            inSpans(ImageSpan(itemIcon, ImageSpan.ALIGN_BASELINE)) { append("\uFFFC") }
            append(" ")
          }
        }
        bold { append(item.label.resolve(context)) }
        append("\n")
        append(item.value ?: context.getString(R.string.lib_permission_description_not_provided))
      }
    }
    if (message.isNotEmpty()) dialog.setMessage(message)
    spec.titleEntries?.let { entries ->
      val title = entries.joinToString(", ") { entry ->
        "${entry.label.resolve(context)} <b>${entry.value.orEmpty()}</b>"
      }
      dialog.setTitle(Html.fromHtml(title, Html.FROM_HTML_MODE_COMPACT))
    }

    spec.sourceUrl?.let { link ->
      dialog.setNeutralButton(R.string.lib_detail_app_props_tip) { _, _ ->
        context.openUrlInBrowser(link)
      }
    }

    dialog.show()
    Telemetry.recordEvent(
      Constants.Event.FEATURE_DIALOG,
      mapOf(Telemetry.Param.CONTENT to context.getString(spec.titleRes))
    )
  }

  private fun FeatureDialogTitleLabel.resolve(context: Context): String {
    return when (this) {
      is FeatureDialogTitleLabel.Resource -> context.getString(res)
      is FeatureDialogTitleLabel.Text -> value
    }
  }

  fun showAppPropDialog(activity: FragmentActivity, packageInfo: PackageInfo?) {
    val pi = packageInfo ?: return

    AppPropBottomSheetDialogFragment()
      .putArguments(EXTRA_PACKAGE_INFO to pi)
      .show(activity.supportFragmentManager, AppPropBottomSheetDialogFragment::class.java.name)
  }

  fun showAppPropDialog(activity: FragmentActivity, props: Map<String, String>) {
    AppPropBottomSheetDialogFragment()
      .putArguments(EXTRA_PROPS to props.toJson())
      .show(activity.supportFragmentManager, AppPropBottomSheetDialogFragment::class.java.name)
  }

  @RequiresApi(Build.VERSION_CODES.R)
  fun showAppInstallSourceDialog(activity: FragmentActivity, packageName: String) {
    AppInstallSourceBSDFragment()
      .putArguments(EXTRA_PACKAGE_NAME to packageName)
      .show(activity.supportFragmentManager, AppInstallSourceBSDFragment::class.java.name)
  }

  fun showAppIconsDialog(context: Context, drawables: List<Drawable>, isFirstMonochrome: Boolean) {
    val dialogDrawables = drawables.map { drawable ->
      drawable.constantState?.newDrawable(context.resources)?.mutate() ?: drawable
    }
    val preferredIconSize = 48.dp
    val spacing = 24.dp
    val flexLayout = object : FlexboxLayout(context) {
      override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = MeasureSpec.getSize(widthMeasureSpec) - paddingStart - paddingEnd
        val columns = ((available + spacing) / (preferredIconSize + spacing)).coerceAtLeast(1)
        val iconPixels = (available - spacing * (columns - 1)).coerceAtLeast(0)
        val size = iconPixels / columns
        val extraPixels = iconPixels % columns
        for (index in 0 until childCount) {
          val column = index % columns
          val params = getChildAt(index).layoutParams as FlexboxLayout.LayoutParams
          // Distribute rounding pixels across columns so the end inset stays exact.
          params.width = size + if (column < extraPixels) 1 else 0
          params.height = params.width
          params.marginStart = if (column == 0) 0 else spacing
          params.topMargin = if (index < columns) 0 else spacing
          params.resolveLayoutDirection(layoutDirection)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
      }
    }.apply {
      layoutParams = LayoutParams(
        LayoutParams.MATCH_PARENT,
        LayoutParams.WRAP_CONTENT
      )
      setPadding(spacing, spacing, spacing, spacing)
      alignItems = AlignItems.FLEX_START
      flexWrap = FlexWrap.WRAP
      justifyContent = JustifyContent.FLEX_START
      flexDirection = FlexDirection.ROW
    }

    @OptIn(ExperimentalBadgeUtils::class)
    fun createBadge(anchor: View) {
      val badge = BadgeDrawable.create(context).apply {
        text = context.getString(R.string.dialog_themed)
        badgeGravity = BadgeDrawable.TOP_START
      }
      BadgeUtils.attachBadgeDrawable(badge, anchor)
    }

    val titleRes = R.string.dialog_themed_and_alternative_app_icons
    dialogDrawables.forEach { drawable ->
      flexLayout.addView(
        AppCompatImageView(context).apply {
          layoutParams = FlexboxLayout.LayoutParams(preferredIconSize, preferredIconSize)
          scaleType = ImageView.ScaleType.FIT_XY
          setImageDrawable(drawable)
          contentDescription = context.getString(titleRes)
          setOnLongClickListener {
            copyToClipboard()
            true
          }
        }
      )
    }
    if (isFirstMonochrome) {
      flexLayout.getChildAt(0)?.let {
        it.post { createBadge(it) }
      }
    }
    val scrollView = ScrollView(context).apply {
      isVerticalScrollBarEnabled = false
      layoutParams = LayoutParams(
        LayoutParams.MATCH_PARENT,
        LayoutParams.WRAP_CONTENT
      )
      addView(flexLayout)
    }

    val dialog = BaseAlertDialogBuilder(context)
      .setIcon(
        dialogDrawables.firstOrNull()?.let {
          it.constantState?.newDrawable(context.resources)?.mutate() ?: it
        }
      )
      .setTitle(titleRes)
      .setView(scrollView)
      .setPositiveButton(android.R.string.ok, null)

    dialog.show()
    Telemetry.recordEvent(
      Constants.Event.FEATURE_DIALOG,
      mapOf(Telemetry.Param.CONTENT to context.getString(titleRes))
    )
  }
}
