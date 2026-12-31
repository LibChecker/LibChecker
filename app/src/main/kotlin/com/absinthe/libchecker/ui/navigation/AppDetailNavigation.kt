package com.absinthe.libchecker.ui.navigation

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.ACTION
import com.absinthe.libchecker.annotation.ACTION_IN_RULES
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_LC_ITEM
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_PACKAGE_NAME
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_REFERENCE_ORIGIN
import com.absinthe.libchecker.domain.app.detail.ui.AppDetailActivity
import com.absinthe.libchecker.domain.app.detail.ui.dialog.LibDetailDialogFragment
import com.absinthe.libchecker.domain.app.detail.ui.dialog.OverlayDetailBottomSheetDialogFragment
import com.absinthe.libchecker.domain.app.list.model.AppListEntry
import com.absinthe.libchecker.domain.rules.RuleInfo
import com.absinthe.libchecker.domain.statistics.reference.ui.EXTRA_REF_LABEL
import com.absinthe.libchecker.domain.statistics.reference.ui.EXTRA_REF_LIST
import com.absinthe.libchecker.domain.statistics.reference.ui.EXTRA_REF_NAME
import com.absinthe.libchecker.domain.statistics.reference.ui.EXTRA_REF_TYPE
import com.absinthe.libchecker.domain.statistics.reference.ui.LibReferenceActivity
import com.absinthe.libchecker.utils.Toasty
import com.absinthe.libchecker.utils.extensions.putArguments

fun FragmentActivity.launchDetailPage(item: AppListEntry, refName: String? = null, refType: Int = NATIVE, forceDetail: Boolean = false) {
  if (item.isArchived) {
    Toasty.showLong(this, R.string.toast_archived_app_detail_unavailable)
    return
  }
  findViewById<View>(androidx.appcompat.R.id.search_src_text)?.clearFocus()
  if (item.abi.toInt() == Constants.OVERLAY && !forceDetail) {
    OverlayDetailBottomSheetDialogFragment()
      .putArguments(EXTRA_LC_ITEM to item.overlayParcel())
      .show(
        supportFragmentManager,
        OverlayDetailBottomSheetDialogFragment::class.java.name
      )
  } else {
    val intent = Intent(this, AppDetailActivity::class.java)
      .putExtra(EXTRA_PACKAGE_NAME, item.packageName)
      .putExtra(EXTRA_REF_NAME, refName)
      .putExtra(EXTRA_REF_TYPE, refType)
    if (this is LibReferenceActivity) {
      this.intent.getStringExtra(EXTRA_REFERENCE_ORIGIN)?.let { intent.putExtra(EXTRA_REFERENCE_ORIGIN, it) }
    }
    runCatching {
      startActivity(intent)
    }.onFailure {
      Toasty.showLong(this, "But why…")
    }
  }
}

// Only the overlay sheet requires a parcel. Regular navigation uses packageName.
private fun AppListEntry.overlayParcel() = this as? LCItem ?: LCItem(
  packageName, label, versionName, versionCode, installedTime, lastUpdatedTime, isSystem, abi, features, targetApi, variant
)

internal fun FragmentManager.showSdkDetail(rule: RuleInfo, enableLibraryInsight: Boolean = true) {
  showLibraryDetail(
    libName = rule.libName,
    type = if (rule.libType == ACTION_IN_RULES) ACTION else rule.libType,
    regexName = rule.regexName,
    enableLibraryInsight = enableLibraryInsight,
    sdkLabel = rule.label
  )
}

internal fun FragmentManager.showLibraryDetail(
  libName: String,
  @LibType type: Int,
  regexName: String? = null,
  isValidLib: Boolean = true,
  enableLibraryInsight: Boolean = false,
  sdkLabel: String? = null
) {
  val tag = LibDetailDialogFragment::class.java.name
  if (isDestroyed || isStateSaved || findFragmentByTag(tag) != null) return
  // Register the dialog before a second tap, without sharing a process-wide flag across hosts.
  LibDetailDialogFragment.newInstance(libName, type, regexName, isValidLib, enableLibraryInsight, sdkLabel).showNow(this, tag)
}

fun Activity.launchLibReferencePage(
  refName: String,
  refLabel: String?,
  refType: Int,
  refList: Array<String>?
) {
  val intent = Intent(this, LibReferenceActivity::class.java)
    .putExtras(
      Bundle().apply {
        putString(EXTRA_REF_NAME, refName)
        putString(EXTRA_REF_LABEL, refLabel)
        putInt(EXTRA_REF_TYPE, refType)
        putStringArray(EXTRA_REF_LIST, refList)
      }
    )
  if (this is AppDetailActivity) {
    referenceOriginPackage?.let { intent.putExtra(EXTRA_REFERENCE_ORIGIN, it) }
  }
  startActivity(intent)
}
