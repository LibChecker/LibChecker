package com.absinthe.libchecker.domain.app.detail.resource

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ResolveAppResourceValueUseCaseContractTest {

  @Test
  fun returnsNullWhenPackageResourcesAreUnavailable() = runBlocking {
    val useCase = ResolveAppResourceValueUseCase(
      InstrumentationRegistry.getInstrumentation().targetContext.packageManager
    )

    val result = useCase(
      ResolveAppResourceValueUseCase.Request(
        packageName = "missing.package",
        resourceId = 1
      )
    )

    assertEquals(null, result)
  }
}
