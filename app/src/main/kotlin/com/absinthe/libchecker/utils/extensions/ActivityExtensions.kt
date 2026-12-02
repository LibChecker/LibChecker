package com.absinthe.libchecker.utils.extensions

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import androidx.activity.result.ActivityResultLauncher
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.FragmentActivity
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.detail.model.DetailExtraBean
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_DETAIL_BEAN
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_LC_ITEM
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_PACKAGE_NAME
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_REFERENCE_ORIGIN
import com.absinthe.libchecker.domain.app.detail.ui.AppDetailActivity
import com.absinthe.libchecker.domain.app.detail.ui.dialog.OverlayDetailBottomSheetDialogFragment
import com.absinthe.libchecker.domain.statistics.reference.ui.EXTRA_REF_LABEL
import com.absinthe.libchecker.domain.statistics.reference.ui.EXTRA_REF_LIST
import com.absinthe.libchecker.domain.statistics.reference.ui.EXTRA_REF_NAME
import com.absinthe.libchecker.domain.statistics.reference.ui.EXTRA_REF_TYPE
import com.absinthe.libchecker.domain.statistics.reference.ui.LibReferenceActivity
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.Toasty
import timber.log.Timber

fun <I> ActivityResultLauncher<I>.launchDocument(context: Context, input: I): Boolean {
  return try {
    launch(input)
    true
  } catch (e: ActivityNotFoundException) {
    Timber.w(e)
    Toasty.showLong(context, R.string.toast_document_picker_unavailable)
    false
  }
}

fun FragmentActivity.launchDetailPage(item: LCItem, refName: String? = null, refType: Int = NATIVE, forceDetail: Boolean = false) {
  if (item.isArchived) {
    Toasty.showLong(this, R.string.toast_archived_app_detail_unavailable)
    return
  }
  findViewById<View>(androidx.appcompat.R.id.search_src_text)?.clearFocus()
  if (item.abi.toInt() == Constants.OVERLAY && !forceDetail) {
    OverlayDetailBottomSheetDialogFragment()
      .putArguments(EXTRA_LC_ITEM to item)
      .show(
        supportFragmentManager,
        OverlayDetailBottomSheetDialogFragment::class.java.name
      )
  } else {
    val intent = Intent(this, AppDetailActivity::class.java)
      .putExtras(
        Bundle().apply {
          putString(EXTRA_PACKAGE_NAME, item.packageName)
          putString(EXTRA_REF_NAME, refName)
          putInt(EXTRA_REF_TYPE, refType)
          putParcelable(
            EXTRA_DETAIL_BEAN,
            DetailExtraBean(
              item.features,
              item.variant
            )
          )
        }
      )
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

fun Activity.isKeyboardShowing(): Boolean {
  val decor = window.decorView
  return if (OsUtils.atLeastR()) {
    decor.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
  } else {
    ViewCompat.getRootWindowInsets(decor)?.isVisible(WindowInsetsCompat.Type.ime()) == true
  }
}
