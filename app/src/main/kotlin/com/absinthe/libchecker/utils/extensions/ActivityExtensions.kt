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
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_LC_ITEM
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_PACKAGE_NAME
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_REFERENCE_ORIGIN
import com.absinthe.libchecker.domain.app.detail.navigation.putDetailExtra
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
  return runCatching {
    launch(input)
    true
  }.getOrElse { e ->
    if (e !is ActivityNotFoundException) throw e
    Timber.w(e)
    Toasty.showLong(context, R.string.toast_document_picker_unavailable)
    false
  }
}

fun Activity.isKeyboardShowing(): Boolean {
  val decor = window.decorView
  return if (OsUtils.atLeastR()) {
    decor.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
  } else {
    ViewCompat.getRootWindowInsets(decor)?.isVisible(WindowInsetsCompat.Type.ime()) == true
  }
}
