package com.absinthe.libchecker.domain.app.list.model

import android.content.ContextWrapper
import android.content.pm.PackageInfo
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.app.list.AndroidAppListIcon
import kotlin.test.Test
import kotlin.test.assertNull

class AppListItemIconDisplayTest {

  @Test
  fun usesPlaceholderForExampleMissingOrIncompletePackage() {
    val context = ContextWrapper(null)
    assertNull(AndroidAppListIcon.create(context, Constants.EXAMPLE_PACKAGE, PackageInfo()))
    assertNull(AndroidAppListIcon.create(context, "missing", null))
    assertNull(AndroidAppListIcon.create(context, "missing", PackageInfo()))
  }
}
