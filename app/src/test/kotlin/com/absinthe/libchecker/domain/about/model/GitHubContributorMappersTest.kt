package com.absinthe.libchecker.domain.about.model

import com.absinthe.libchecker.api.bean.GitHubContributorResp
import org.junit.Assert.assertEquals
import org.junit.Test

class GitHubContributorMappersTest {

  @Test
  fun filtersBotsMergesAliasesAndSortsByContributions() {
    val contributors = listOf(
      GitHubContributorResp(
        login = "maintainer",
        name = "Main Name",
        htmlUrl = "https://github.com/maintainer",
        type = "User",
        contributions = 3
      ),
      GitHubContributorResp(
        login = "contributor-bot",
        name = "Bot User",
        type = "User",
        contributions = 99
      ),
      GitHubContributorResp(
        login = "alias",
        htmlUrl = "https://github.com/alias",
        type = "User",
        contributions = 7
      ),
      GitHubContributorResp(
        name = "alias",
        email = "alias@example.com",
        type = "User",
        contributions = 8
      )
    )

    val result = contributors
      .filterBotContributors()
      .mergeContributorAliases()
      .toDeveloperInfos()

    assertEquals(
      listOf(
        DeveloperInfo(
          name = "alias",
          desc = "Contributor, 15 commits",
          github = "https://github.com/alias",
          avatarUrl = "https://avatars.githubusercontent.com/u/116417672"
        ),
        DeveloperInfo(
          name = "maintainer",
          desc = "Contributor, 3 commits",
          github = "https://github.com/maintainer",
          avatarUrl = "https://avatars.githubusercontent.com/u/116417672"
        )
      ),
      result
    )
  }
}
