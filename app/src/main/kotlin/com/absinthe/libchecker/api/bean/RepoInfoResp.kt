package com.absinthe.libchecker.api.bean

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class RepoInfoResp(
  @SerialName("pushed_at") val pushedAt: String
)
