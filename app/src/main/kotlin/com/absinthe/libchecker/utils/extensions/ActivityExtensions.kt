package com.absinthe.libchecker.utils.extensions

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.view.WindowInsets
import androidx.activity.result.ActivityResultLauncher
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.absinthe.libchecker.R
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
