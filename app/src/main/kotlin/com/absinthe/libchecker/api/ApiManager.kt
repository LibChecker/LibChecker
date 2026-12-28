package com.absinthe.libchecker.api

import com.absinthe.libchecker.compat.DnsCompat
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.utils.JsonUtil
import com.absinthe.libchecker.utils.extensions.unsafeLazy
import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

private const val WORKING_BRANCH = "v4"

object ApiManager {

  private const val MAX_JSON_BYTES = 2L * 1024 * 1024

  private const val GITHUB_ROOT_URL =
    "https://raw.githubusercontent.com/LibChecker/LibChecker-Rules/$WORKING_BRANCH/"
  private const val GITLAB_ROOT_URL =
    "https://gitlab.com/zhaobozhen/LibChecker-Rules/-/raw/$WORKING_BRANCH/"

  const val GITHUB_NEW_ISSUE_URL =
    "https://github.com/LibChecker/LibChecker-Rules/issues/new?labels=&template=submit_new_rule.yml"

  const val GITHUB_API_REPO_INFO = "https://api.github.com/repos/{owner}/{repo}"
  const val GITHUB_API_REPO_CONTRIBUTORS = "https://api.github.com/repos/{owner}/{repo}/contributors"

  const val ANDROID_VERSION_DISTRIBUTION_URL = "https://dl.google.com/android/studio/metadata/distributions.json"

  const val ASSETS_REPO_BASE_URL = "https://api.github.com/repos/LibChecker/assets/contents/"
  const val ASSETS_REPO_FALLBACK_BASE_URL = "https://gh.absinthe.life/raw.githubusercontent.com/LibChecker/assets/main/"

  fun rulesRoot(repository: String) = when (repository) {
    Constants.REPO_GITHUB -> GITHUB_ROOT_URL
    Constants.REPO_GITLAB -> GITLAB_ROOT_URL
    else -> GITHUB_ROOT_URL
  }

  fun rulesRootsInPreferenceOrder(repository: String): List<String> = when (repository) {
    Constants.REPO_GITLAB -> listOf(GITLAB_ROOT_URL, GITHUB_ROOT_URL)
    else -> listOf(GITHUB_ROOT_URL, GITLAB_ROOT_URL)
  }

  fun rulesV5Root(repository: String) = rulesRoot(repository).replace("/v4/", "/rules-data/")

  private const val CHART_ROOT_URL = "${GITHUB_ROOT_URL}chart/cloud/v2/"
  val chartRulesManifestUrl = "${CHART_ROOT_URL}manifest.json"
  val chartRulesBundleUrl = "${CHART_ROOT_URL}chart.bundle"

  val okHttpClient by unsafeLazy {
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

  // Retrofit buffers JSON and HTTP errors. Check the decompressed body here,
  // leaving the shared download client and streaming SDK documents untouched.
  private fun limitJsonResponse(chain: Interceptor.Chain): Response {
    val response = chain.proceed(chain.request())
    if (!response.isSuccessful) {
      response.close()
      return response.newBuilder().body(ResponseBody.EMPTY).build()
    }
    try {
      val body = response.body
      if (body.contentLength() > MAX_JSON_BYTES || body.source().request(MAX_JSON_BYTES + 1)) {
        throw IOException("JSON response exceeds size limit")
      }
      return response
    } catch (failure: Throwable) {
      response.close()
      throw failure
    }
  }

  @PublishedApi
  internal val retrofit by unsafeLazy {
    Retrofit.Builder()
      .addConverterFactory(JsonUtil.json.asConverterFactory("application/json".toMediaType()))
      .client(okHttpClient.newBuilder().addInterceptor(::limitJsonResponse).build())
      .baseUrl(GITHUB_ROOT_URL)
      .build()
  }

  inline fun <reified T : Any> create(): T = retrofit.create(T::class.java)
}
