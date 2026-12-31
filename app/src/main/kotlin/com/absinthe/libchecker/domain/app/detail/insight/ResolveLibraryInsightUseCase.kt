package com.absinthe.libchecker.domain.app.detail.insight

import android.content.pm.PackageInfo
import android.icu.util.ULocale
import com.absinthe.libchecker.domain.app.detail.presentation.DetailAnalysisSession
import com.absinthe.libchecker.domain.app.detail.presentation.DetailAnalysisTarget
import com.absinthe.libchecker.domain.app.detail.presentation.LibraryInsightTarget
import java.util.Locale

class ResolveLibraryInsightUseCase(
  repository: LibraryInsightRepository,
  validator: LibraryInsightDefinitionValidator,
  private val probeEngine: LibraryInsightProbeEngine,
  private val resolveLanguageAndScript: (Locale) -> String? = ::resolveLikelyLanguageAndScript
) {

  private val resolver = LibraryInsightResolver(repository, validator, ::labelKeys)

  internal fun bind(session: DetailAnalysisSession<*>, info: PackageInfo): LibraryInsightTarget {
    val installed = session.target is DetailAnalysisTarget.Installed
    return LibraryInsightTarget { key, localeTag, nativeLibrary, catalog, onSupported ->
      session.read {
        if (nativeLibrary) {
          resolveNativeLibrary(key, info, localeTag, installed, catalog)
        } else {
          invoke(key, info, localeTag, installed, catalog, onSupported)
        }
      }
    }
  }

  suspend operator fun invoke(
    libraryUuid: String,
    packageInfo: PackageInfo,
    localeTag: String,
    installed: Boolean = true,
    prefetchedCatalog: LibraryInsightCatalog? = null,
    onSupported: () -> Unit = {}
  ): LibraryInsightResult {
    return resolver(libraryUuid, localeTag, prefetchedCatalog, onSupported) { definition ->
      probeEngine.probe(packageInfo, definition, installed)
    }
  }

  suspend fun resolveNativeLibrary(
    name: String,
    packageInfo: PackageInfo,
    localeTag: String,
    installed: Boolean = true,
    prefetchedCatalog: LibraryInsightCatalog? = null
  ): LibraryInsightResult {
    return resolver.resolveNativeLibrary(name, localeTag, prefetchedCatalog) { definition ->
      probeEngine.probe(packageInfo, definition, installed)
    }
  }

  private fun labelKeys(localeTag: String): List<String> {
    val locale = Locale.forLanguageTag(localeTag.replace('_', '-'))
    return listOfNotNull(locale.toLanguageTag(), resolveLanguageAndScript(locale), locale.language)
  }
}

private fun resolveLikelyLanguageAndScript(locale: Locale): String? {
  val likelyLocale = ULocale.addLikelySubtags(ULocale.forLocale(locale))
  return likelyLocale.script.takeIf(String::isNotBlank)?.let { "${likelyLocale.language}-$it" }
}
