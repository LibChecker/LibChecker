package com.absinthe.libchecker.ui.base

import android.content.pm.PackageInfo
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.Options
import me.zhanghai.android.appiconloader.AppIconLoader

internal class PackageIconFetcherFactory(private val loader: AppIconLoader) : Fetcher.Factory<PackageInfo> {
  override fun create(data: PackageInfo, options: Options, imageLoader: ImageLoader): Fetcher? {
    val application = data.applicationInfo ?: return null
    return Fetcher {
      ImageFetchResult(loader.loadIcon(application).asImage(), isSampled = true, dataSource = DataSource.DISK)
    }
  }
}
