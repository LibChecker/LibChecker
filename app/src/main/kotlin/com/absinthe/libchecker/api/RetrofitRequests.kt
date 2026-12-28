package com.absinthe.libchecker.api

import com.absinthe.libchecker.BuildConfig
import com.absinthe.libchecker.api.bean.AndroidDistribution
import com.absinthe.libchecker.api.bean.GetAppUpdateInfo
import com.absinthe.libchecker.api.bean.GitHubContributorResp
import com.absinthe.libchecker.api.bean.LibDetailBean
import com.absinthe.libchecker.api.bean.RepoInfoResp
import com.absinthe.libchecker.api.request.AndroidDistributionRequest
import com.absinthe.libchecker.api.request.CloudRuleBundleRequest
import com.absinthe.libchecker.api.request.GetAppUpdateRequest
import com.absinthe.libchecker.api.request.GitHubRequest
import com.absinthe.libchecker.api.request.LibDetailRequest
import com.absinthe.libchecker.api.request.NetworkFailure
import com.absinthe.libchecker.api.request.RulesDocumentRequest
import com.absinthe.libchecker.domain.rules.RuleBundleManifest
import com.absinthe.libchecker.utils.JsonUtil
import java.io.EOFException
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerializationException
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Headers
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Streaming
import retrofit2.http.Url

private const val MAX_JSON_BYTES = 2L * 1024 * 1024
private const val CHANNEL = "channel"

private interface JsonService {
  @GET(ApiUrls.ANDROID_VERSION_DISTRIBUTION_URL)
  suspend fun requestDistribution(): Response<List<AndroidDistribution>>

  @GET
  suspend fun requestV5Manifest(@Url url: String): Response<RuleBundleManifest>

  @Headers(
    "Accept: application/vnd.github+json",
    "X-GitHub-Api-Version: 2022-11-28",
    "User-Agent: LibChecker"
  )
  @GET(ApiUrls.GITHUB_API_REPO_INFO)
  suspend fun requestRepoInfo(
    @Path("owner") owner: String,
    @Path("repo") repo: String,
    @Header("Authorization") authorization: String?
  ): Response<RepoInfoResp>

  @Headers(
    "Accept: application/vnd.github+json",
    "X-GitHub-Api-Version: 2022-11-28",
    "User-Agent: LibChecker"
  )
  @GET(ApiUrls.GITHUB_API_REPO_CONTRIBUTORS)
  suspend fun requestContributors(
    @Path("owner") owner: String,
    @Path("repo") repo: String,
    @Header("Authorization") authorization: String?,
    @Query("per_page") perPage: Int,
    @Query("page") page: Int,
    @Query("anon") includeAnonymous: Int = 1
  ): Response<List<GitHubContributorResp>>

  @GET
  suspend fun requestLibDetail(
    @Url url: String,
    @Header("Referer") referer: String = BuildConfig.APPLICATION_ID
  ): Response<LibDetailBean>

  @Headers("Accept: application/vnd.github.raw")
  @GET("${ApiUrls.ASSETS_REPO_BASE_URL}{$CHANNEL}.json?ref=main")
  suspend fun requestAppUpdateInfo(
    @Path(CHANNEL) channel: String,
    @Header("Authorization") authorization: String?,
    @Header("Referer") referer: String = BuildConfig.APPLICATION_ID
  ): Response<GetAppUpdateInfo>

  @GET("https://raw.githubusercontent.com/LibChecker/assets/main/{$CHANNEL}.json")
  suspend fun requestDirectAppUpdateInfo(
    @Path(CHANNEL) channel: String,
    @Header("Referer") referer: String = BuildConfig.APPLICATION_ID
  ): Response<GetAppUpdateInfo>

  @GET("${ApiUrls.ASSETS_REPO_FALLBACK_BASE_URL}{$CHANNEL}.json")
  suspend fun requestFallbackAppUpdateInfo(
    @Path(CHANNEL) channel: String,
    @Header("Referer") referer: String = BuildConfig.APPLICATION_ID
  ): Response<GetAppUpdateInfo>
}

internal class RetrofitRequests(client: OkHttpClient) :
  AndroidDistributionRequest,
  CloudRuleBundleRequest,
  GetAppUpdateRequest,
  GitHubRequest,
  LibDetailRequest {
  private val service by lazy {
    retrofitBuilder(client, MAX_JSON_BYTES)
      .addConverterFactory(JsonUtil.json.asConverterFactory("application/json".toMediaType()))
      .build().create(JsonService::class.java)
  }

  override suspend fun requestDistribution() = networkCall { service.requestDistribution().requireBody() }

  override suspend fun requestV5Manifest(url: String) = networkCall { service.requestV5Manifest(url).requireBody() }

  override suspend fun requestRepoInfo(owner: String, repo: String, authorization: String?) = networkCall {
    service.requestRepoInfo(owner, repo, authorization).requireBody()
  }

  override suspend fun requestContributors(owner: String, repo: String, authorization: String?, page: Int, perPage: Int) = networkCall {
    service.requestContributors(owner, repo, authorization, perPage, page).requireBody()
  }

  override suspend fun requestLibDetail(root: String, categoryDir: String, libName: String) = networkCall {
    val url = root.toHttpUrl().newBuilder().addPathSegments(categoryDir).addPathSegments("$libName.json").build()
    service.requestLibDetail(url.toString()).requireBody()
  }

  override suspend fun requestAppUpdateInfo(channel: String, authorization: String?) = networkCall {
    service.requestAppUpdateInfo(channel, authorization).requireBody()
  }

  override suspend fun requestDirectAppUpdateInfo(channel: String) = networkCall {
    service.requestDirectAppUpdateInfo(channel).requireBody()
  }

  override suspend fun requestFallbackAppUpdateInfo(channel: String) = networkCall {
    service.requestFallbackAppUpdateInfo(channel).requireBody()
  }
}

private interface DocumentService {
  @GET
  @Streaming
  suspend fun get(@Url url: String, @Header("Referer") referer: String): Response<ResponseBody>
}

internal fun rulesDocumentRequest(client: OkHttpClient): RulesDocumentRequest {
  val service = retrofitBuilder(client, null).build().create(DocumentService::class.java)
  return RulesDocumentRequest { url, maxBytes ->
    networkCall { service.get(url, BuildConfig.APPLICATION_ID).requireBody().readBytesWithinLimit(maxBytes) }
  }
}

private fun retrofitBuilder(client: OkHttpClient, limit: Long?): Retrofit.Builder {
  val builder = client.newBuilder()
  // Retrofit buffers error bodies even for @Streaming. Retain only status and headers.
  builder.interceptors().add(
    0,
    Interceptor { chain ->
      val response = chain.proceed(chain.request())
      if (!response.isSuccessful) {
        response.close()
        return@Interceptor response.newBuilder().body(ResponseBody.EMPTY).build()
      }
      // The converter buffers JSON. Streaming SDK documents enforce their own smaller limits.
      if (limit != null) {
        try {
          val body = response.body
          if (body.contentLength() > limit || body.source().request(limit + 1)) {
            throw IOException("JSON response exceeds size limit")
          }
        } catch (failure: Throwable) {
          response.close()
          throw failure
        }
      }
      response
    }
  )
  return Retrofit.Builder().baseUrl(ApiUrls.GITHUB_ROOT_URL).client(builder.build())
}

private fun <T> Response<T>.requireBody(): T {
  if (!isSuccessful) {
    errorBody()?.close()
    throw NetworkFailure.Http(code(), headers()["X-RateLimit-Limit"], headers()["X-RateLimit-Remaining"], headers()["X-RateLimit-Reset"])
  }
  return body() ?: throw NetworkFailure.InvalidResponse()
}

private suspend inline fun <T> networkCall(block: () -> T): T {
  currentCoroutineContext().ensureActive()
  return try {
    block()
  } catch (failure: Exception) {
    currentCoroutineContext().ensureActive()
    throw when (failure) {
      is EOFException, is SerializationException -> NetworkFailure.InvalidResponse(failure)
      is IOException -> NetworkFailure.Transport(failure)
      else -> failure
    }
  }
}
