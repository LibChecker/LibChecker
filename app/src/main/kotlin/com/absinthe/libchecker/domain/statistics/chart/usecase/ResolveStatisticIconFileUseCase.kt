package com.absinthe.libchecker.domain.statistics.chart.usecase

import android.content.Context
import android.graphics.drawable.Drawable
import coil3.SingletonImageLoader
import coil3.asDrawable
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ResolveStatisticIconFileUseCase {
  internal fun iconRequest(context: Context, path: String) = ImageRequest.Builder(context).data(File(path)).build()

  suspend operator fun invoke(context: Context, path: String): Drawable? = withContext(Dispatchers.IO) {
    val request = iconRequest(context, path)
    when (val result = SingletonImageLoader.get(context).execute(request)) {
      is SuccessResult -> result.image.asDrawable(context.resources)
      else -> null
    }
  }
}
