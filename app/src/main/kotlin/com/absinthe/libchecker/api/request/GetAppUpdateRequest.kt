package com.absinthe.libchecker.api.request

import com.absinthe.libchecker.api.bean.GetAppUpdateInfo

interface GetAppUpdateRequest {
  suspend fun requestAppUpdateInfo(channel: String, authorization: String?): GetAppUpdateInfo?
  suspend fun requestDirectAppUpdateInfo(channel: String): GetAppUpdateInfo?
  suspend fun requestFallbackAppUpdateInfo(channel: String): GetAppUpdateInfo?
}
