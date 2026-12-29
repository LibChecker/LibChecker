package com.absinthe.libchecker.domain.app.list.export

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinVersionInferenceHints
import com.absinthe.libchecker.domain.app.buildmetadata.from
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.extensions.getVersionCode
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import timber.log.Timber

interface ExportPackageSource {
  fun archive(path: String, flags: Int): PackageInfo?
  fun query(packageName: String, flags: Int): PackageInfo
}

internal class ExportIssues {
  val missing = mutableSetOf<String>()

  inline fun <T> read(section: String, block: () -> T): T? {
    return runCatching {
      block()
    }.getOrElseRecoverable { failure ->
      missing.add(section)
      Timber.w(failure, "Incomplete export section: $section")
      null
    }
  }
}

internal class ExportPackageReader(
  private val source: ExportPackageSource,
  private val base: PackageInfo,
  private val issues: ExportIssues
) {
  var replacement: PackageInfo? = null
    private set

  private val componentNames = linkedSetOf<String>()

  fun inferenceHints(application: PackageInfo): KotlinVersionInferenceHints {
    val instrumentation = query("instrumentation", PackageManager.GET_INSTRUMENTATION)
    val hints = KotlinVersionInferenceHints.from(application, instrumentation)
    return hints.copy(entryPointClassNames = hints.entryPointClassNames + componentNames)
  }

  suspend fun read(section: String, flags: Int): PackageInfo? {
    currentCoroutineContext().ensureActive()
    return query(section, flags)
  }

  private fun query(section: String, flags: Int): PackageInfo? {
    return issues.read(section) {
      val result = source.query(base.packageName, flags)
      check(result.packageName == base.packageName)
      // Archive lookups for frozen apps can omit installation timestamps.
      val timestampChanged = base.lastUpdateTime != 0L && result.lastUpdateTime != 0L && base.lastUpdateTime != result.lastUpdateTime
      val path = base.applicationInfo?.sourceDir
      if (result.getVersionCode() != base.getVersionCode() || timestampChanged || (path != null && result.applicationInfo?.sourceDir != path)) {
        replacement = result
        issues.missing.add("package changed")
        return null
      }
      result
    }
  }

  suspend fun components(section: String, flags: Int): PackageInfo? {
    val result = loadComponents(section, flags) ?: return null
    // Keep only normalized names, including alias targets, after each focused Binder reply.
    componentNames.addAll(KotlinVersionInferenceHints.from(base, result).entryPointClassNames)
    return result
  }

  private suspend fun loadComponents(section: String, flags: Int): PackageInfo? {
    read("$section metadata", flags or PackageManager.GET_META_DATA)?.let { return it }
    read(section, flags)?.let { return it }
    val path = base.applicationInfo?.sourceDir ?: return null
    currentCoroutineContext().ensureActive()
    return issues.read("$section archive") {
      val archive = source.archive(path, flags or PackageManager.GET_META_DATA or PackageManager.MATCH_DISABLED_COMPONENTS)
      archive?.takeIf { it.packageName == base.packageName && it.getVersionCode() == base.getVersionCode() }
    }
  }

  @Suppress("DEPRECATION")
  suspend fun signing(): PackageInfo? {
    if (OsUtils.atLeastP()) {
      val signed = read("signing history", PackageManager.GET_SIGNING_CERTIFICATES)
      if (signed?.signingInfo != null) return signed
      issues.missing.add("signing history")
    }
    return read("signatures", PackageManager.GET_SIGNATURES)
  }
}
