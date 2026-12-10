package com.absinthe.libchecker.data.settings

import android.content.SharedPreferences
import androidx.core.content.edit
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.settings.repository.GitHubCredentialsRepository
import com.absinthe.libchecker.utils.GitHubTokenStore
import com.absinthe.libchecker.utils.SPUtils

class EncryptedGitHubCredentialsRepository(
  private val preferences: SharedPreferences = SPUtils.sp,
  private val readToken: () -> String = GitHubTokenStore::get,
  private val writeToken: (String) -> Boolean = GitHubTokenStore::set
) : GitHubCredentialsRepository {
  override val version: Int
    get() = preferences.getInt(Constants.PREF_GITHUB_API_TOKEN_VERSION, 0)

  override var token: String
    get() {
      val token = readToken()
      if (token.isNotEmpty()) {
        return token
      }

      val legacyToken = preferences
        .getString(Constants.PREF_GITHUB_API_TOKEN, null)
        ?.trim()
        .orEmpty()
      if (legacyToken.isNotEmpty()) {
        if (writeToken(legacyToken)) {
          preferences.edit { remove(Constants.PREF_GITHUB_API_TOKEN) }
          return legacyToken
        }
        preferences.edit { remove(Constants.PREF_GITHUB_API_TOKEN) }
        return String()
      }
      return String()
    }
    set(value) {
      val token = value.trim()
      if (token == this.token) {
        preferences.edit { remove(Constants.PREF_GITHUB_API_TOKEN) }
        return
      }

      preferences.edit { remove(Constants.PREF_GITHUB_API_TOKEN) }
      if (writeToken(token)) {
        preferences.edit { putInt(Constants.PREF_GITHUB_API_TOKEN_VERSION, version + 1) }
      }
    }

  private companion object {
    const val GITHUB_API_ROOT_URL = "https://api.github.com/"
  }

  private val githubApiAuthorizationHeader: String?
    get() = token
      .trim()
      .takeIf { it.isNotEmpty() }
      ?.let { "Bearer $it" }

  override fun authorizationHeaderFor(url: String): String? {
    return githubApiAuthorizationHeader.takeIf { url.startsWith(GITHUB_API_ROOT_URL) }
  }
}
