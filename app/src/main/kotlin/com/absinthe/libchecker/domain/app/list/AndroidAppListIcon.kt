package com.absinthe.libchecker.domain.app.list

import android.content.Context
import android.content.pm.PackageInfo
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.app.list.model.AppListItemIconDisplay
import com.absinthe.libchecker.utils.apk.PackageIconKey

internal data class AndroidAppListIcon(
  val packageInfo: PackageInfo,
  val key: PackageIconKey
) : AppListItemIconDisplay {
  override val cacheKey get() = key.value

  companion object {
    fun create(context: Context, packageName: String, info: PackageInfo?): AndroidAppListIcon? {
      if (packageName == Constants.EXAMPLE_PACKAGE || info == null) return null
      val key = PackageIconKey.create(info, context) ?: return null
      return AndroidAppListIcon(info, key)
    }
  }
}
