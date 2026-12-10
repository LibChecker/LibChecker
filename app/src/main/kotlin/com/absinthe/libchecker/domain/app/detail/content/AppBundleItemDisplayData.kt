package com.absinthe.libchecker.domain.app.detail.content

import android.content.Context
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.app.detail.model.AppBundleDisplayData
import com.absinthe.libchecker.domain.app.detail.model.AppBundleItem
import com.absinthe.libchecker.domain.app.detail.model.buildDetailItemDescription
import com.absinthe.libchecker.domain.app.detail.packageinfo.AppDetailPackageFile
import com.absinthe.libchecker.domain.app.detail.packageinfo.AppDetailPackageSize
import com.absinthe.libchecker.domain.app.model.FileSizeFormatter
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer.STRING_ABI_MAP
import java.text.NumberFormat
import java.util.IllformedLocaleException
import java.util.Locale

internal fun buildAppBundleItemDisplayData(context: Context, packageSize: AppDetailPackageSize, sizes: FileSizeFormatter): AppBundleDisplayData {
  val locale = context.resources.configuration.locales[0]
  val percentFormat = NumberFormat.getPercentInstance(locale).apply {
    minimumFractionDigits = 1
    maximumFractionDigits = 1
  }
  val items = packageSize.files.map { file ->
    val fraction = packageSize.fractionOfTotal(file)
    val sizeText = sizes.format(context, file.size, showBytes = false)
    val percentText = percentFormat.format(fraction)
    val kindText = when (val kind = file.splitKind()) {
      AppBundleSplitKind.Base -> context.getString(R.string.app_bundle_base_apk)
      AppBundleSplitKind.NativeLibs -> context.getString(R.string.ref_category_native)
      AppBundleSplitKind.Density -> context.getString(R.string.app_bundle_density_resources)
      is AppBundleSplitKind.Language -> context.getString(R.string.app_bundle_language_resources, kind.locale.getDisplayName(locale))
      AppBundleSplitKind.Other -> context.getString(R.string.app_bundle_feature_split)
    }
    AppBundleItem(
      nameText = file.name,
      kindText = kindText,
      sizeText = sizeText,
      fraction = fraction,
      percentText = percentText,
      contentDescription = buildDetailItemDescription(file.name, kindText, sizeText, percentText),
      sourceFile = file.sourceFile
    )
  }
  return AppBundleDisplayData(items, sizes.format(context, packageSize.totalSize, showBytes = false))
}

internal sealed interface AppBundleSplitKind {
  data object Base : AppBundleSplitKind
  data object NativeLibs : AppBundleSplitKind
  data object Density : AppBundleSplitKind
  data class Language(val locale: Locale) : AppBundleSplitKind
  data object Other : AppBundleSplitKind
}

private val knownLanguages by lazy {
  Locale.getAvailableLocales().mapTo(mutableSetOf()) { it.language } + Locale.getISOLanguages()
}
private val densityQualifier = Regex("ldpi|mdpi|tvdpi|hdpi|xhdpi|xxhdpi|xxxhdpi|nodpi|anydpi|[0-9]+dpi")
private val androidRegionQualifier = Regex("-r(?=[A-Z]{2}$|[0-9]{3}$)")

internal fun AppDetailPackageFile.splitKind(): AppBundleSplitKind {
  if (isBase) return AppBundleSplitKind.Base
  val split = name.removeSuffix(".apk")
  val qualifier = when {
    split.startsWith("split_config.") -> split.removePrefix("split_config.")
    split.startsWith("split_") && ".config." in split -> split.substringAfterLast(".config.")
    else -> return AppBundleSplitKind.Other
  }
  if (qualifier in STRING_ABI_MAP) return AppBundleSplitKind.NativeLibs
  if (densityQualifier.matches(qualifier)) return AppBundleSplitKind.Density
  val tag = qualifier.removePrefix("b+").replace('+', '-').replace('_', '-').replace(androidRegionQualifier, "-")
  val locale = runCatching {
    Locale.Builder().setLanguageTag(tag).build()
  }.getOrElse { failure ->
    if (failure !is IllformedLocaleException) throw failure
    return AppBundleSplitKind.Other
  }
  return if (locale.language.isNotEmpty() && locale.language in knownLanguages) {
    AppBundleSplitKind.Language(locale)
  } else {
    AppBundleSplitKind.Other
  }
}
