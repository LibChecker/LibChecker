package com.absinthe.libchecker.data.about

import com.absinthe.libchecker.api.ApiUrls
import com.absinthe.libchecker.api.bean.GitHubContributorResp
import com.absinthe.libchecker.api.request.GitHubRequest
import com.absinthe.libchecker.api.request.NetworkFailure
import com.absinthe.libchecker.domain.about.model.DeveloperInfo
import com.absinthe.libchecker.domain.about.model.filterBotContributors
import com.absinthe.libchecker.domain.about.model.mergeContributorAliases
import com.absinthe.libchecker.domain.about.model.toDeveloperInfos
import com.absinthe.libchecker.domain.about.repository.GitHubContributorsRepository
import com.absinthe.libchecker.domain.settings.repository.GitHubCredentialsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import timber.log.Timber

class AndroidGitHubContributorsRepository(
  private val credentials: GitHubCredentialsRepository,
  private val request: GitHubRequest
) : GitHubContributorsRepository {
  override suspend fun load(): List<DeveloperInfo> = withContext(Dispatchers.IO) {
    try {
      loadWithAuthFallback(credentials.authorizationHeaderFor(ApiUrls.GITHUB_API_REPO_CONTRIBUTORS))
    } catch (failure: NetworkFailure.Http) {
      Timber.e(
        failure,
        "GitHub contributors request failed: code=%d, rateLimit=%s, remaining=%s, reset=%s",
        failure.status,
        failure.rateLimit,
        failure.remaining,
        failure.reset
      )
      throw failure
    } catch (failure: Exception) {
      if (failure !is CancellationException) Timber.e(failure)
      throw failure
    }
  }

  private suspend fun loadWithAuthFallback(authorization: String?): List<DeveloperInfo> = try {
    loadContributorDeveloperInfo(authorization)
  } catch (failure: NetworkFailure.Http) {
    if (authorization == null || (failure.status != 401 && failure.status != 403)) throw failure
    currentCoroutineContext().ensureActive()
    Timber.w(failure, "Authenticated GitHub contributors request failed, retrying without token.")
    loadContributorDeveloperInfo(null)
  }

  private suspend fun loadContributorDeveloperInfo(
    authorization: String?
  ): List<DeveloperInfo> {
    return getAllContributors(authorization)
      .filterBotContributors()
      .mergeContributorAliases()
      .toDeveloperInfos()
  }

  private suspend fun getAllContributors(
    authorization: String?
  ): List<GitHubContributorResp> {
    val contributors = mutableListOf<GitHubContributorResp>()
    var page = 1
    do {
      val pageItems = request.requestContributors(
        owner = GITHUB_OWNER,
        repo = GITHUB_REPO,
        authorization = authorization,
        perPage = GITHUB_PAGE_SIZE,
        page = page
      )
      contributors += pageItems
      page++
    } while (pageItems.size == GITHUB_PAGE_SIZE)
    return contributors
  }

  private companion object {
    const val GITHUB_OWNER = "LibChecker"
    const val GITHUB_REPO = "LibChecker"
    const val GITHUB_PAGE_SIZE = 100
  }
}
