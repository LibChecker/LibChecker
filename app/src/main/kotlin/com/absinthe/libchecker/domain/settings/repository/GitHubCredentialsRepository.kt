package com.absinthe.libchecker.domain.settings.repository

interface GitHubCredentialsRepository {
  var token: String
  val version: Int
  fun authorizationHeaderFor(url: String): String?
}
