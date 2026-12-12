package com.absinthe.libchecker.domain.app.detail.presentation

import androidx.lifecycle.ViewModel
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.domain.app.detail.action.DetailItemResolver
import com.absinthe.libchecker.domain.app.detail.model.LibraryDetailHeaderDisplay
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/** Library descriptions belong to the dialog, even when its host has no app analysis session. */
internal class LibraryDetailViewModel(
  private val resolver: DetailItemResolver,
  private val settings: RuleSettingsRepository
) : ViewModel() {
  fun selectRuleLanguage(language: String) {
    settings.preferredRuleLanguage = language
  }

  suspend fun load(
    libName: String,
    @LibType type: Int,
    regexName: String?,
    onHeader: (LibraryDetailHeaderDisplay) -> Unit
  ) = coroutineScope {
    val content = async {
      resolver(DetailItemResolver.Request(libName, type, regexName, isValidLib = true, preferredLocale = settings.preferredRuleLanguage))
    }
    val header = resolver.getHeader(DetailItemResolver.HeaderRequest(libName, type, isValidLib = true))
    onHeader(header)
    header to content.await()
  }
}
