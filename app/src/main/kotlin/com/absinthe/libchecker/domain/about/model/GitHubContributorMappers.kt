package com.absinthe.libchecker.domain.about.model

import com.absinthe.libchecker.api.bean.GitHubContributorResp
import com.absinthe.libchecker.constant.URLManager
import java.util.Locale

private const val MAINTAINER_LOGIN = "zhaobozhen"
private const val DEFAULT_AVATAR_URL = "https://avatars.githubusercontent.com/u/116417672"

internal fun List<GitHubContributorResp>.filterBotContributors(): List<GitHubContributorResp> = filterNot(GitHubContributorResp::isBot)

internal fun List<GitHubContributorResp>.mergeContributorAliases(): List<GitHubContributorResp> {
  val merged = linkedMapOf<String, GitHubContributorResp>()
  forEach { contributor ->
    val key = contributor.identityKey() ?: return@forEach
    val existing = merged[key]
    merged[key] = existing?.mergeWith(contributor) ?: contributor
  }
  return merged.values.toList()
}

internal fun List<GitHubContributorResp>.toDeveloperInfos(): List<DeveloperInfo> = sortedByDescending(GitHubContributorResp::contributions).mapNotNull(GitHubContributorResp::toDeveloperInfo)

private fun GitHubContributorResp.isBot(): Boolean {
  val fields = listOfNotNull(login, name, email)
    .map { it.lowercase(Locale.US) }
  return type.equals("Bot", ignoreCase = true) ||
    fields.any {
      it.endsWith("[bot]") ||
        it.endsWith("-bot") ||
        it.endsWith("bot")
    }
}

private fun GitHubContributorResp.identityKey(): String? {
  return (
    login?.takeIf { it.isNotBlank() }
      ?: name?.takeIf { it.isNotBlank() }
    )
    ?.lowercase(Locale.US)
}

private fun GitHubContributorResp.mergeWith(other: GitHubContributorResp): GitHubContributorResp {
  val preferredProfile = if (other.profileScore() > profileScore()) other else this
  val fallback = if (preferredProfile === this) other else this
  return preferredProfile.copy(
    name = preferredProfile.name ?: fallback.name,
    email = preferredProfile.email ?: fallback.email,
    contributions = contributions + other.contributions
  )
}

private fun GitHubContributorResp.profileScore(): Int {
  var score = 0
  if (!login.isNullOrBlank() && !htmlUrl.isNullOrBlank()) {
    score += 2
  }
  if (!avatarUrl.isNullOrBlank()) {
    score += 1
  }
  return score
}

private fun GitHubContributorResp.toDeveloperInfo(): DeveloperInfo? {
  val displayName = login?.takeIf { it.isNotBlank() }
    ?: name?.takeIf { it.isNotBlank() }
    ?: return null
  val githubUrl = htmlUrl?.takeIf { it.isNotBlank() }
    ?: login
      ?.takeIf { it.isNotBlank() }
      ?.let { "https://github.com/$it" }
    ?: URLManager.GITHUB_REPO_PAGE
  val avatar = avatarUrl?.takeIf { it.isNotBlank() } ?: DEFAULT_AVATAR_URL
  return DeveloperInfo(
    name = displayName,
    desc = toDescription(),
    github = githubUrl,
    avatarUrl = avatar
  )
}

private fun GitHubContributorResp.toDescription(): String {
  val role = if (isMaintainer()) "Maintainer" else "Contributor"
  val commitText = if (contributions == 1) "1 commit" else "$contributions commits"
  return "$role, $commitText"
}

private fun GitHubContributorResp.isMaintainer(): Boolean {
  return login.equals(MAINTAINER_LOGIN, ignoreCase = true) ||
    htmlUrl?.substringAfterLast("/")?.equals(MAINTAINER_LOGIN, ignoreCase = true) == true
}
