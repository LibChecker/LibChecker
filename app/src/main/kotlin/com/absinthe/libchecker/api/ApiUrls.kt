package com.absinthe.libchecker.api

import com.absinthe.libchecker.constant.Constants
import okhttp3.HttpUrl.Companion.toHttpUrl

private const val WORKING_BRANCH = "v4"

object ApiUrls {
  private const val GITHUB_RAW = "https://raw.githubusercontent.com/LibChecker/LibChecker-Rules/"
  private const val GITLAB_RAW = "https://gitlab.com/zhaobozhen/LibChecker-Rules/-/raw/"
  internal const val GITHUB_ROOT_URL = "$GITHUB_RAW$WORKING_BRANCH/"
  internal const val RULES_API_PATH = "/repos/LibChecker/LibChecker-Rules/contents/"

  const val GITHUB_NEW_ISSUE_URL =
    "https://github.com/LibChecker/LibChecker-Rules/issues/new?labels=&template=submit_new_rule.yml"

  const val GITHUB_API_REPO_INFO = "https://api.github.com/repos/{owner}/{repo}"
  const val GITHUB_API_REPO_CONTRIBUTORS = "https://api.github.com/repos/{owner}/{repo}/contributors"

  const val ANDROID_VERSION_DISTRIBUTION_URL = "https://dl.google.com/android/studio/metadata/distributions.json"

  const val ASSETS_REPO_BASE_URL = "https://api.github.com/repos/LibChecker/assets/contents/"
  const val ASSETS_REPO_FALLBACK_BASE_URL = "https://gh.absinthe.life/raw.githubusercontent.com/LibChecker/assets/main/"

  const val ASSETS_RAW_ROOT = "https://raw.githubusercontent.com/LibChecker/assets/main/"
  const val CHART_PATH = "chart/cloud/v2/"

  fun rulesRootsInPreferenceOrder(repository: String, branch: String = WORKING_BRANCH): List<String> {
    val github = "$GITHUB_RAW$branch/"
    val gitlab = "$GITLAB_RAW$branch/"
    return if (repository == Constants.REPO_GITLAB) listOf(gitlab, github) else listOf(github, gitlab)
  }

  fun rulesSources(repository: String, data: Boolean = false): List<String> {
    val branch = if (data) "rules-data" else WORKING_BRANCH
    return rulesRootsInPreferenceOrder(repository, branch) + "https://api.github.com$RULES_API_PATH?ref=$branch"
  }

  fun file(root: String, path: String) = root.toHttpUrl().newBuilder().addPathSegments(path).build().toString()
}
