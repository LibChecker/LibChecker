package com.absinthe.libchecker.api.request

/** Failures a remote data source can act on. Cancellation always propagates separately. */
sealed class NetworkFailure(message: String, cause: Throwable? = null) : Exception(message, cause) {
  class Http(
    val status: Int,
    val rateLimit: String? = null,
    val remaining: String? = null,
    val reset: String? = null
  ) : NetworkFailure("HTTP $status")

  class Transport(cause: Throwable) : NetworkFailure("Network request failed", cause)
  class InvalidResponse(cause: Throwable? = null) : NetworkFailure("Invalid response", cause)
}
