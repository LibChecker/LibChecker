package com.absinthe.libchecker.data.about

import com.absinthe.libchecker.api.ApiManager
import com.absinthe.libchecker.api.bean.GitHubContributorResp
import com.absinthe.libchecker.api.request.CloudRuleBundleRequest
import com.absinthe.libchecker.domain.about.model.DeveloperInfo
import com.absinthe.libchecker.domain.about.model.filterBotContributors
import com.absinthe.libchecker.domain.about.model.mergeContributorAliases
import com.absinthe.libchecker.domain.about.model.toDeveloperInfos
import com.absinthe.libchecker.domain.about.repository.GitHubContributorsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import retrofit2.HttpException
import timber.log.Timber

class AndroidGitHubContributorsRepository : GitHubContributorsRepository {
  override suspend fun load(authorization: String?): List<DeveloperInfo> = withContext(Dispatchers.IO) {
    val request = ApiManager.create<CloudRuleBundleRequest>()
    runCatching {
      request.loadContributorDeveloperInfo(authorization)
    }.recoverCatching {
      if (authorization != null && it.shouldRetryWithoutAuthorization()) {
        Timber.w(it, "Authenticated GitHub contributors request failed, retrying without token.")
        request.loadContributorDeveloperInfo(null)
      } else {
        throw it
      }
    }.getOrThrow()
  }

  private suspend fun CloudRuleBundleRequest.loadContributorDeveloperInfo(
    authorization: String?
  ): List<DeveloperInfo> {
    return getAllContributors(authorization)
      .filterBotContributors()
      .mergeContributorAliases()
      .toDeveloperInfos()
  }

  private suspend fun CloudRuleBundleRequest.getAllContributors(
    authorization: String?
  ): List<GitHubContributorResp> {
    val contributors = mutableListOf<GitHubContributorResp>()
    var page = 1
    do {
      val pageItems = requestContributors(
        owner = GITHUB_OWNER,
        repo = GITHUB_REPO,
        authorization = authorization,
        page = page
      )
      contributors += pageItems
      page++
    } while (pageItems.size == GITHUB_PAGE_SIZE)
    return contributors
  }

  private fun Throwable.shouldRetryWithoutAuthorization(): Boolean {
    return this is HttpException && (code() == 401 || code() == 403)
  }

  private companion object {
    const val GITHUB_OWNER = "LibChecker"
    const val GITHUB_REPO = "LibChecker"
    const val GITHUB_PAGE_SIZE = 100
  }
}
