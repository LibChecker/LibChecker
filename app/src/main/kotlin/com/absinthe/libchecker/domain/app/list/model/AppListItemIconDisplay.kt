package com.absinthe.libchecker.domain.app.list.model

import android.content.Context
import android.content.pm.PackageInfo
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.utils.apk.PackageIconKey

data class AppListItemIconDisplay(
  val packageInfo: PackageInfo,
  val key: PackageIconKey
) {
  companion object {
    fun create(context: Context, packageName: String, info: PackageInfo?): AppListItemIconDisplay? {
      if (packageName == Constants.EXAMPLE_PACKAGE || info == null) return null
      val key = PackageIconKey.create(info, context) ?: return null
      return AppListItemIconDisplay(info, key)
    }
  }
}
