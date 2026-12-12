package com.absinthe.libchecker.domain.app.detail.packageinfo

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.absinthe.libchecker.domain.app.detail.trace.TRACE_DETAIL_GET_PACKAGE_INFO
import com.absinthe.libchecker.domain.app.detail.trace.TRACE_DETAIL_LOAD_PACKAGE
import com.absinthe.libchecker.domain.app.detail.trace.traceDetailSuspendSection
import com.absinthe.libchecker.domain.app.model.sameInstallation
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.extensions.isArchivedPackage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import timber.log.Timber

class GetAppDetailPackageUseCase(
  private val installedAppRepository: InstalledAppRepository,
  // The repository's nullable lookup cannot distinguish a failed Binder call
  // from NameNotFoundException. Avoid parsing frozen APKs for this probe.
  private val probe: (String) -> PackageInfo = { PackageUtils.getPackageInfo(it, needAchieve = false) }
) {

  suspend operator fun invoke(packageName: String): Result = withContext(Dispatchers.IO) {
    traceDetailSuspendSection(TRACE_DETAIL_LOAD_PACKAGE) {
      val packageInfo = traceDetailSuspendSection(TRACE_DETAIL_GET_PACKAGE_INFO) {
        installedAppRepository.getPackageInfo(
          packageName = packageName,
          flags = PackageManager.GET_PERMISSIONS or PackageManager.GET_META_DATA,
          resolveFrozenArchiveInfo = false
        )
      } ?: return@traceDetailSuspendSection Result.NotFound

      classify(packageInfo) ?: Result.NotFound
    }
  }

  // Null means keep the session. Confirm apparent removals after the replacement
  // window; a failed lookup is not evidence of an uninstall.
  internal suspend fun replacementFor(previous: PackageInfo): Result? = withContext(Dispatchers.IO) {
    val name = previous.packageName
    val first = inspect(name)
    val current = if (first == Result.NotFound || first == null) {
      delay(150)
      val retry = inspect(name)
      if (retry == Result.NotFound && first == null) return@withContext null
      retry
    } else {
      first
    }
    if (current !is Result.Available) return@withContext current
    if (current.packageInfo.sameInstallation(previous)) return@withContext null
    // Acquire the complete header before discarding the old analysis. A second
    // update or transient failure can race the narrow probe.
    when (val fresh = invoke(name)) {
      is Result.Available -> fresh.takeUnless { it.packageInfo.sameInstallation(previous) }
      Result.Archived -> Result.Archived
      Result.NotFound -> null
    }
  }

  private fun inspect(name: String): Result? = runCatching {
    probe(name).takeIf { it.packageName == name }?.let(::classify)
  }.getOrElseRecoverable { error ->
    if (error is PackageManager.NameNotFoundException) {
      Result.NotFound
    } else {
      Timber.w(error, "Unable to check the current installation")
      null
    }
  }

  private fun classify(info: PackageInfo): Result? {
    if (info.isArchivedPackage()) return Result.Archived
    val app = info.applicationInfo ?: return null
    if (app.flags and ApplicationInfo.FLAG_INSTALLED == 0) return Result.NotFound
    return Result.Available(info)
  }

  sealed interface Result {
    data class Available(val packageInfo: PackageInfo) : Result
    data object Archived : Result
    data object NotFound : Result
  }
}
