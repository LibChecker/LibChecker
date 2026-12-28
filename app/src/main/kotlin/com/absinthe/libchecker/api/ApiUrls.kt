package com.absinthe.libchecker.api

import com.absinthe.libchecker.constant.Constants

private const val WORKING_BRANCH = "v4"

object ApiUrls {
  internal const val GITHUB_ROOT_URL =
    "https://raw.githubusercontent.com/LibChecker/LibChecker-Rules/$WORKING_BRANCH/"
  private const val GITLAB_ROOT_URL =
    "https://gitlab.com/zhaobozhen/LibChecker-Rules/-/raw/$WORKING_BRANCH/"

  const val GITHUB_NEW_ISSUE_URL =
    "https://github.com/LibChecker/LibChecker-Rules/issues/new?labels=&template=submit_new_rule.yml"

  const val GITHUB_API_REPO_INFO = "https://api.github.com/repos/{owner}/{repo}"
  const val GITHUB_API_REPO_CONTRIBUTORS = "https://api.github.com/repos/{owner}/{repo}/contributors"

  const val ANDROID_VERSION_DISTRIBUTION_URL = "https://dl.google.com/android/studio/metadata/distributions.json"

  const val ASSETS_REPO_BASE_URL = "https://api.github.com/repos/LibChecker/assets/contents/"
  const val ASSETS_REPO_FALLBACK_BASE_URL = "https://gh.absinthe.life/raw.githubusercontent.com/LibChecker/assets/main/"

  fun rulesRoot(repository: String) = when (repository) {
    Constants.REPO_GITHUB -> GITHUB_ROOT_URL
    Constants.REPO_GITLAB -> GITLAB_ROOT_URL
    else -> GITHUB_ROOT_URL
  }

  fun rulesRootsInPreferenceOrder(repository: String): List<String> = when (repository) {
    Constants.REPO_GITLAB -> listOf(GITLAB_ROOT_URL, GITHUB_ROOT_URL)
    else -> listOf(GITHUB_ROOT_URL, GITLAB_ROOT_URL)
  }

  fun rulesV5Root(repository: String) = rulesRoot(repository).replace("/v4/", "/rules-data/")

  private const val CHART_ROOT_URL = "${GITHUB_ROOT_URL}chart/cloud/v2/"
  val chartRulesManifestUrl = "${CHART_ROOT_URL}manifest.json"
  val chartRulesBundleUrl = "${CHART_ROOT_URL}chart.bundle"
}
