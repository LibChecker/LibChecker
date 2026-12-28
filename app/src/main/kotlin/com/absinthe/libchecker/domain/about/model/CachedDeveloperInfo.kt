package com.absinthe.libchecker.domain.about.model

import kotlinx.serialization.Serializable

@Serializable
data class CachedDeveloperInfo(
  val name: String,
  val desc: String,
  val github: String,
  val avatarUrl: String
)
