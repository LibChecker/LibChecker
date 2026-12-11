package com.absinthe.libchecker.api.request

import com.absinthe.libchecker.BuildConfig
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Streaming
import retrofit2.http.Url

interface RulesDocumentRequest {
  @GET
  @Streaming
  suspend fun get(
    @Url url: String,
    @Header("Referer") referer: String = BuildConfig.APPLICATION_ID
  ): Response<ResponseBody>
}

internal fun Retrofit.rulesDocumentRequest(client: OkHttpClient): RulesDocumentRequest {
  // Retrofit buffers non-2xx bodies even for @Streaming methods. Mirror fallback only needs the status.
  val discardErrorBody = Interceptor { chain ->
    val response = chain.proceed(chain.request())
    if (response.isSuccessful) {
      response
    } else {
      response.close()
      response.newBuilder().body(ResponseBody.EMPTY).build()
    }
  }
  val builder = client.newBuilder()
  builder.interceptors().add(0, discardErrorBody)
  return newBuilder().client(builder.build()).build().create(RulesDocumentRequest::class.java)
}
