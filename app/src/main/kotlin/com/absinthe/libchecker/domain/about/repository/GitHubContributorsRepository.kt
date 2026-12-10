package com.absinthe.libchecker.domain.about.repository

import com.absinthe.libchecker.domain.about.model.DeveloperInfo

interface GitHubContributorsRepository {
  suspend fun load(authorization: String?): List<DeveloperInfo>
}
