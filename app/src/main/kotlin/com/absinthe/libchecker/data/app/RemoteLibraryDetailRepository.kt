package com.absinthe.libchecker.data.app

import com.absinthe.libchecker.api.ApiManager
import com.absinthe.libchecker.api.bean.LibDetailBean
import com.absinthe.libchecker.api.request.CloudRuleBundleRequest
import com.absinthe.libchecker.api.request.LibDetailRequest
import com.absinthe.libchecker.api.request.libraryDetailUrl
import com.absinthe.libchecker.domain.app.repository.LibraryDetailRepository
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import com.absinthe.libchecker.domain.settings.repository.GitHubCredentialsRepository
import retrofit2.HttpException

class RemoteLibraryDetailRepository(
  private val credentials: GitHubCredentialsRepository,
  private val settings: RuleSettingsRepository
) : LibraryDetailRepository {
  @Volatile
  private var isGitHubReachable = true
  private val libDetailRequest: LibDetailRequest = ApiManager.create()
  private val cloudRuleBundleRequest: CloudRuleBundleRequest = ApiManager.create()

  override suspend fun requestLibraryDetail(categoryDir: String, libPath: String): LibDetailBean {
    return libDetailRequest.requestLibDetail(libraryDetailUrl(ApiManager.rulesRoot(settings.remoteRepository), categoryDir, libPath))
  }

  override suspend fun getRepoPushedAt(owner: String, repo: String): String? {
    val authorization = credentials.authorizationHeaderFor(ApiManager.GITHUB_API_REPO_INFO)
    if (!isGitHubReachable && authorization == null) return null
    return runCatching {
      cloudRuleBundleRequest.requestRepoInfo(
        owner = owner,
        repo = repo,
        authorization = authorization
      )?.pushedAt.also {
        isGitHubReachable = true
      }
    }.onFailure {
      if (it is HttpException && authorization == null) {
        isGitHubReachable = false
      }
    }.getOrNull()
  }
}
