package com.absinthe.libchecker.domain.statistics.chart.usecase

import java.net.URI

// Keep the JVM parser's host and user-info semantics for published chart definitions.
fun ValidateStatisticCatalogUseCase(): ValidateStatisticCatalogUseCase = ValidateStatisticCatalogUseCase(::isHttpsReference)

private fun isHttpsReference(url: String): Boolean {
  return runCatching { URI(url) }.getOrNull()?.let { uri ->
    uri.scheme.equals("https", ignoreCase = true) &&
      !uri.host.isNullOrBlank() &&
      uri.userInfo == null
  } == true
}
