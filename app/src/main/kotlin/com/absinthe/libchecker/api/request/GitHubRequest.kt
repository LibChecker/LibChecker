package com.absinthe.libchecker.api.request

import com.absinthe.libchecker.api.bean.GitHubContributorResp
import com.absinthe.libchecker.api.bean.RepoInfoResp

interface GitHubRequest {
  suspend fun requestRepoInfo(owner: String, repo: String, authorization: String?): RepoInfoResp?

  suspend fun requestContributors(
    owner: String,
    repo: String,
    authorization: String?,
    page: Int,
    perPage: Int
  ): List<GitHubContributorResp>
}
