package com.absinthe.libchecker.domain.statistics.chart.usecase

import androidx.test.platform.app.InstrumentationRegistry
import coil3.SingletonImageLoader
import coil3.Uri
import coil3.filePath
import coil3.request.Options
import org.junit.Assert.assertEquals
import org.junit.Test

class ResolveStatisticIconFileUseCaseTest {
  @Test
  fun preservesLiteralFileNameWithUriDelimiters() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val path = "/icons/chart#1%20?.svg"
    val request = ResolveStatisticIconFileUseCase().iconRequest(context, path)
    val uri = SingletonImageLoader.get(context).components.map(request.data, Options(context)) as Uri
    assertEquals(path, uri.filePath)
  }
}
