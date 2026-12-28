package com.absinthe.libchecker.data.app

import com.absinthe.libchecker.api.ApiUrls
import com.absinthe.libchecker.api.bean.LibDetailBean
import com.absinthe.libchecker.api.request.GitHubRequest
import com.absinthe.libchecker.api.request.LibDetailRequest
import com.absinthe.libchecker.api.request.NetworkFailure
import com.absinthe.libchecker.domain.app.repository.LibraryDetailRepository
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import com.absinthe.libchecker.domain.settings.repository.GitHubCredentialsRepository
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class RemoteLibraryDetailRepository(
  private val credentials: GitHubCredentialsRepository,
  private val settings: RuleSettingsRepository,
  private val libDetailRequest: LibDetailRequest,
  private val github: GitHubRequest
) : LibraryDetailRepository {
  @Volatile
  private var isGitHubReachable = true

  override suspend fun requestLibraryDetail(categoryDir: String, libPath: String): LibDetailBean {
    return libDetailRequest.loadDetail(settings.remoteRepository, categoryDir, libPath)
  }

  override suspend fun getRepoPushedAt(owner: String, repo: String): String? {
    val authorization = credentials.authorizationHeaderFor(ApiUrls.GITHUB_API_REPO_INFO)
    if (!isGitHubReachable && authorization == null) return null
    return runCatching {
      github.requestRepoInfo(
        owner = owner,
        repo = repo,
        authorization = authorization
      )?.pushedAt.also {
        isGitHubReachable = true
      }
    }.getOrElseRecoverable {
      if (it is NetworkFailure.Http && authorization == null) {
        isGitHubReachable = false
      }
      null
    }
  }
}

internal suspend fun LibDetailRequest.loadDetail(repository: String, categoryDir: String, libPath: String): LibDetailBean {
  val (primary, mirror) = ApiUrls.rulesRootsInPreferenceOrder(repository)
  try {
    return requestLibDetail(primary, categoryDir, libPath)
  } catch (failure: NetworkFailure) {
    when (failure) {
      is NetworkFailure.Http -> if (failure.status != 429 && failure.status !in 500..599) throw failure
      is NetworkFailure.InvalidResponse -> throw failure
      is NetworkFailure.Transport -> Unit
    }
  }
  currentCoroutineContext().ensureActive()
  return requestLibDetail(mirror, categoryDir, libPath)
}
