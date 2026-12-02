package com.absinthe.libchecker.ui.base

import android.content.Context
import android.content.pm.PackageInfo
import android.content.res.Configuration
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.Options
import com.absinthe.libchecker.R
import me.zhanghai.android.appiconloader.AppIconLoader

internal class PackageIconFetcherFactory : Fetcher.Factory<PackageInfo> {
  private var lastConfiguration: Configuration? = null
  private var lastLoader: AppIconLoader? = null

  @Synchronized
  private fun loaderFor(context: Context): AppIconLoader {
    val config = context.resources.configuration
    val previous = lastLoader
    if (previous != null && lastConfiguration == config) return previous
    val scoped = context.applicationContext.createConfigurationContext(config)
    val size = scoped.resources.getDimensionPixelSize(R.dimen.app_icon_size)
    return AppIconLoader(size, false, scoped).also {
      lastConfiguration = Configuration(config)
      lastLoader = it
    }
  }

  override fun create(data: PackageInfo, options: Options, imageLoader: ImageLoader): Fetcher? {
    val application = data.applicationInfo ?: return null
    return Fetcher {
      ImageFetchResult(loaderFor(options.context).loadIcon(application).asImage(), isSampled = true, dataSource = DataSource.DISK)
    }
  }
}
