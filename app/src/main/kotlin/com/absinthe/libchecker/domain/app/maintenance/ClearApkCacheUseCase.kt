package com.absinthe.libchecker.domain.app.maintenance

import android.content.Context
import com.absinthe.libchecker.utils.apk.ApkArchiveCache
import com.absinthe.libchecker.utils.extensions.requireAvailableCacheDir
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ClearApkCacheUseCase(
  private val context: Context
) {

  suspend operator fun invoke() = withContext(Dispatchers.IO) {
    ApkArchiveCache.removeOrphanImports(context.cacheDir)
    context.externalCacheDir?.let(ApkArchiveCache::removeOrphanImports)
    context.requireAvailableCacheDir()
  }
}
