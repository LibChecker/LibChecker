package com.absinthe.libchecker.data.app

import com.absinthe.libchecker.api.ApiUrls
import com.absinthe.libchecker.api.InFlight
import com.absinthe.libchecker.api.SourceRace
import com.absinthe.libchecker.api.bean.LibDetailBean
import com.absinthe.libchecker.api.request.GitHubRequest
import com.absinthe.libchecker.api.request.LibDetailRequest
import com.absinthe.libchecker.api.request.NetworkFailure
import com.absinthe.libchecker.domain.app.repository.LibraryDetailRepository
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import com.absinthe.libchecker.domain.settings.repository.GitHubCredentialsRepository
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable

class RemoteLibraryDetailRepository(
  private val credentials: GitHubCredentialsRepository,
  private val settings: RuleSettingsRepository,
  private val libDetailRequest: LibDetailRequest,
  private val github: GitHubRequest,
  private val race: SourceRace
) : LibraryDetailRepository {

  private val details = InFlight<Triple<String, String, String>, LibDetailBean>()

  override suspend fun requestLibraryDetail(categoryDir: String, libPath: String): LibDetailBean {
    val repo = settings.remoteRepository
    return details.get(Triple(repo, categoryDir, libPath)) {
      libDetailRequest.loadDetail(repo, categoryDir, libPath, race)
    }
  }

  override suspend fun getRepoPushedAt(owner: String, repo: String): String? {
    val authorization = credentials.authorizationHeaderFor(ApiUrls.GITHUB_API_REPO_INFO)
    return runCatching {
      github.requestRepoInfo(
        owner = owner,
        repo = repo,
        authorization = authorization
      )?.pushedAt
    }.getOrElseRecoverable { null }
  }
}

internal suspend fun LibDetailRequest.loadDetail(
  repository: String,
  categoryDir: String,
  libPath: String,
  race: SourceRace = SourceRace()
): LibDetailBean = race.fetch(ApiUrls.rulesSources(repository), retry = {
  it is NetworkFailure.Transport || (it is NetworkFailure.Http && (it.status == 429 || it.status in 500..599))
}) { requestLibDetail(it, categoryDir, libPath) }
