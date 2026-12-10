package com.absinthe.libchecker.domain.about.ui

import android.os.Bundle
import android.view.View
import androidx.lifecycle.lifecycleScope
import com.absinthe.libchecker.api.ApiManager
import com.absinthe.libchecker.constant.URLManager
import com.absinthe.libchecker.domain.about.model.CachedDeveloperInfo
import com.absinthe.libchecker.domain.about.model.DeveloperInfo
import com.absinthe.libchecker.domain.about.model.DevelopersDialogAction
import com.absinthe.libchecker.domain.about.model.DevelopersDialogState
import com.absinthe.libchecker.domain.about.repository.GitHubContributorsRepository
import com.absinthe.libchecker.domain.about.ui.view.DevelopersDialogView
import com.absinthe.libchecker.domain.settings.repository.GitHubCredentialsRepository
import com.absinthe.libchecker.ui.base.BaseBottomSheetViewDialogFragment
import com.absinthe.libchecker.utils.JsonUtil
import com.absinthe.libchecker.utils.SPUtils
import com.absinthe.libchecker.utils.extensions.addPaddingTop
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.openUrlInBrowser
import com.squareup.moshi.Types
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import retrofit2.HttpException
import timber.log.Timber

class DevelopersDialogFragment : BaseBottomSheetViewDialogFragment<DevelopersDialogView>() {

  private val credentials: GitHubCredentialsRepository by inject()
  private val gitHubContributorsRepository: GitHubContributorsRepository by inject()
  private var dialogState: DevelopersDialogState? = null

  override fun initRootView(): DevelopersDialogView = DevelopersDialogView(requireContext())

  override fun init() {
    maxPeekHeightPercentage = 0.8f
    root.addPaddingTop(16.dp)
  }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    dialogState?.let { root.bind(it, ::handleAction) }
    val authorization = credentials.authorizationHeaderFor(ApiManager.GITHUB_API_REPO_CONTRIBUTORS)
    val tokenCacheKey = credentials.version.toString()
    val cached = cachedItems
    if (cached != null) {
      render(DevelopersDialogState.Content(cached.items))
      if (!cached.shouldRefresh(tokenCacheKey)) {
        return
      }
    }

    val diskCache = if (cached == null) {
      readCachedItems()?.also {
        cachedItems = it
        render(DevelopersDialogState.Content(it.items))
      }
    } else {
      null
    }
    if (diskCache != null && !diskCache.shouldRefresh(tokenCacheKey)) {
      return
    }

    viewLifecycleOwner.lifecycleScope.launch {
      val hasVisibleItems = cached != null || diskCache != null
      if (!hasVisibleItems) {
        render(DevelopersDialogState.Loading)
      }
      val result = runCatching {
        gitHubContributorsRepository.load(authorization)
      }
      result.onSuccess {
        if (it.isNotEmpty()) {
          cachedItems = DeveloperInfoCache(
            items = it,
            cachedAt = System.currentTimeMillis(),
            tokenCacheKey = tokenCacheKey
          )
          cacheItems(it, tokenCacheKey)
          render(DevelopersDialogState.Content(it))
        } else if (!hasVisibleItems) {
          render(DevelopersDialogState.Content(fallbackItems))
        }
      }.onFailure {
        if (it is CancellationException) throw it
        it.logGitHubRequestFailure()
        if (!hasVisibleItems) {
          render(DevelopersDialogState.Content(fallbackItems))
        }
      }
    }
  }

  private fun render(state: DevelopersDialogState) {
    dialogState = state
    root.bind(state, ::handleAction)
  }

  private fun handleAction(action: DevelopersDialogAction) {
    when (action) {
      is DevelopersDialogAction.OpenProfile -> requireContext().openUrlInBrowser(action.url)
    }
  }

  private fun readCachedItems(): DeveloperInfoCache? {
    val cacheVersion = SPUtils.getValue(PREF_DEVELOPERS_CACHE_VERSION, 0)
    if (cacheVersion != DEVELOPERS_CACHE_VERSION) {
      return null
    }
    val json = SPUtils.getValue(PREF_DEVELOPERS_CACHE, "")
    if (json.isEmpty()) {
      return null
    }
    val items = runCatching { developerCacheAdapter.fromJson(json) }
      .getOrNull()
      ?.map { it.toDeveloperInfo() }
      ?.takeIf { it.isNotEmpty() }
      ?: return null
    val cachedAt = SPUtils.getValue(PREF_DEVELOPERS_CACHE_TIMESTAMP, 0L)
    val tokenCacheKey = SPUtils.getValue(PREF_DEVELOPERS_CACHE_TOKEN_KEY, "")
    return DeveloperInfoCache(items, cachedAt, tokenCacheKey)
  }

  private fun cacheItems(items: List<DeveloperInfo>, tokenCacheKey: String) {
    val json = developerCacheAdapter.toJson(items.map { it.toCachedDeveloperInfo() })
    SPUtils.putValue(PREF_DEVELOPERS_CACHE, json)
    SPUtils.putValue(PREF_DEVELOPERS_CACHE_TIMESTAMP, System.currentTimeMillis())
    SPUtils.putValue(PREF_DEVELOPERS_CACHE_TOKEN_KEY, tokenCacheKey)
    SPUtils.putValue(PREF_DEVELOPERS_CACHE_VERSION, DEVELOPERS_CACHE_VERSION)
  }

  private fun Throwable.logGitHubRequestFailure() {
    if (this is HttpException) {
      val headers = response()?.headers()
      Timber.e(
        this,
        "GitHub contributors request failed: code=%d, rateLimit=%s, remaining=%s, reset=%s",
        code(),
        headers?.get("X-RateLimit-Limit"),
        headers?.get("X-RateLimit-Remaining"),
        headers?.get("X-RateLimit-Reset")
      )
    } else {
      Timber.e(this)
    }
  }

  private fun DeveloperInfo.toCachedDeveloperInfo(): CachedDeveloperInfo {
    return CachedDeveloperInfo(
      name = name,
      desc = desc,
      github = github,
      avatarUrl = avatarUrl
    )
  }

  private fun CachedDeveloperInfo.toDeveloperInfo(): DeveloperInfo {
    return DeveloperInfo(
      name = name,
      desc = desc,
      github = github,
      avatarUrl = avatarUrl
    )
  }

  private data class DeveloperInfoCache(
    val items: List<DeveloperInfo>,
    val cachedAt: Long,
    val tokenCacheKey: String
  ) {
    fun shouldRefresh(currentTokenCacheKey: String): Boolean {
      return cachedAt <= 0 ||
        System.currentTimeMillis() - cachedAt > DEVELOPERS_CACHE_VALID_DURATION ||
        tokenCacheKey != currentTokenCacheKey
    }
  }

  companion object {
    private const val PREF_DEVELOPERS_CACHE = "developers_cache"
    private const val PREF_DEVELOPERS_CACHE_TIMESTAMP = "developers_cache_timestamp"
    private const val PREF_DEVELOPERS_CACHE_TOKEN_KEY = "developers_cache_token_key"
    private const val PREF_DEVELOPERS_CACHE_VERSION = "developers_cache_version"
    private const val DEVELOPERS_CACHE_VERSION = 2
    private const val DEVELOPERS_CACHE_VALID_DURATION = 24 * 60 * 60 * 1000L

    private var cachedItems: DeveloperInfoCache? = null
    private val developerCacheAdapter by lazy {
      JsonUtil.moshi.adapter<List<CachedDeveloperInfo>>(
        Types.newParameterizedType(List::class.java, CachedDeveloperInfo::class.java)
      )
    }

    private val fallbackItems = listOf(
      DeveloperInfo(
        "Absinthe",
        "Maintainer",
        "https://github.com/zhaobozhen",
        "https://avatars.githubusercontent.com/u/25247117"
      ),
      DeveloperInfo(
        "Goooler",
        "Code Tidy & Optimize",
        "https://github.com/Goooler",
        "https://avatars.githubusercontent.com/u/10363352"
      ),
      DeveloperInfo(
        "qhy040404",
        "Developer",
        "https://github.com/qhy040404",
        "https://avatars.githubusercontent.com/u/45379733"
      ),
      DeveloperInfo(
        "Source Code",
        URLManager.GITHUB_REPO_PAGE,
        URLManager.GITHUB_REPO_PAGE,
        "https://avatars.githubusercontent.com/u/116417672"
      )
    )
  }
}
