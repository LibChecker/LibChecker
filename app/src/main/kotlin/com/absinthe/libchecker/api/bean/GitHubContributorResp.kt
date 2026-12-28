package com.absinthe.libchecker.api.bean

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class GitHubContributorResp(
  val login: String? = null,
  val name: String? = null,
  val email: String? = null,
  @SerialName("avatar_url") val avatarUrl: String? = null,
  @SerialName("html_url") val htmlUrl: String? = null,
  val type: String? = null,
  val contributions: Int
)
