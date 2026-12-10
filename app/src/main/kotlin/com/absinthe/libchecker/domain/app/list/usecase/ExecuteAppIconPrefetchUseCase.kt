package com.absinthe.libchecker.domain.app.list.usecase

import android.content.Context
import coil3.ImageLoader
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class ExecuteAppIconPrefetchUseCase {
  suspend operator fun invoke(
    context: Context,
    loader: ImageLoader,
    requests: List<Pair<String, (ImageRequest.Builder) -> Unit>>
  ) = withContext(Dispatchers.IO) {
    requests.forEach { (key, configure) ->
      coroutineContext.ensureActive()
      if (loader.memoryCache?.get(MemoryCache.Key(key)) != null) return@forEach
      loader.execute(
        ImageRequest.Builder(context).memoryCacheKey(key).let { builder ->
          configure(builder)
          builder.build()
        }
      )
    }
  }
}
