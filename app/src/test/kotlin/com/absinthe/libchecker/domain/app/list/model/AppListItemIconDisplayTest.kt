package com.absinthe.libchecker.domain.app.list.model

import android.content.ContextWrapper
import android.content.pm.PackageInfo
import com.absinthe.libchecker.constant.Constants
import org.junit.Assert.assertNull
import org.junit.Test

class AppListItemIconDisplayTest {

  @Test
  fun usesPlaceholderForExampleMissingOrIncompletePackage() {
    val context = ContextWrapper(null)
    assertNull(AppListItemIconDisplay.create(context, Constants.EXAMPLE_PACKAGE, PackageInfo()))
    assertNull(AppListItemIconDisplay.create(context, "missing", null))
    assertNull(AppListItemIconDisplay.create(context, "missing", PackageInfo()))
  }
}
