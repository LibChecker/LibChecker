package com.absinthe.libchecker.api

import com.absinthe.libchecker.compat.DnsCompat
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient

object ApiManager {
  val okHttpClient by lazy {
    OkHttpClient.Builder()
      .connectTimeout(30, TimeUnit.SECONDS)
      .readTimeout(30, TimeUnit.SECONDS)
      .writeTimeout(30, TimeUnit.SECONDS)
      .apply {
        // Enables Encrypted Client Hello where the platform and network security config allow it.
        DnsCompat.echCapableDns?.let(::dns)
      }
      .addInterceptor { chain ->
        val request = chain.request()
        val isOfficialGitHubApi =
          request.url.scheme == "https" && request.url.host == "api.github.com"
        val safeRequest = if (request.header("Authorization") != null && !isOfficialGitHubApi) {
          request.newBuilder().removeHeader("Authorization").build()
        } else {
          request
        }
        chain.proceed(safeRequest)
      }
      .addInterceptor(AndroidDevelopersInterceptor())
      .build()
  }

  internal val requests by lazy { RetrofitRequests(okHttpClient) }
}
