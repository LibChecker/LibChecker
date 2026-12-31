package com.absinthe.libchecker.api

import com.absinthe.libchecker.domain.settings.repository.GitHubCredentialsRepository
import java.util.concurrent.atomic.AtomicLong
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody

internal class GitHubApiInterceptor(
  private val credentials: GitHubCredentialsRepository,
  private val now: () -> Long = { System.currentTimeMillis() / 1000 }
) : Interceptor {
  private val anonymousReset = AtomicLong()

  override fun intercept(chain: Interceptor.Chain): Response {
    val original = chain.request()
    val url = original.url
    if (!url.isHttps || url.host != "api.github.com" || url.port != 443) {
      return chain.proceed(original.newBuilder().removeHeader("Authorization").build())
    }
    val request = if (url.encodedPath.startsWith(ApiUrls.RULES_API_PATH)) {
      original.newBuilder().header("Accept", "application/vnd.github.raw+json").apply {
        credentials.authorizationHeaderFor(url.toString())?.let { header("Authorization", it) }
      }.build()
    } else {
      original
    }
    // A private API response or its request headers must never enter the shared disk cache.
    val uncached = request.newBuilder().header("Cache-Control", "no-store, no-cache").build()
    if (request.header("Authorization") != null) return chain.proceed(uncached)

    val reset = anonymousReset.get()
    if (reset > now()) {
      return Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
        .code(429).message("GitHub anonymous quota exhausted")
        .header("X-RateLimit-Remaining", "0").header("X-RateLimit-Reset", reset.toString())
        .body(ResponseBody.EMPTY).build()
    }
    val response = chain.proceed(uncached)
    if (response.header("X-RateLimit-Remaining") == "0" || response.code == 429) {
      val until = response.header("Retry-After")?.toLongOrNull()?.let { now() + it }
        ?: response.header("X-RateLimit-Reset")?.toLongOrNull() ?: (now() + 60)
      anonymousReset.updateAndGet { maxOf(it, until) }
    }
    return response
  }
}
