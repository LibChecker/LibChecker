package com.absinthe.libchecker.data.statistics

import android.content.pm.PackageManager
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinVersionInferenceHints
import com.absinthe.libchecker.domain.app.buildmetadata.PackageBuildVersions
import com.absinthe.libchecker.domain.app.buildmetadata.ZipBuildInput
import com.absinthe.libchecker.domain.app.buildmetadata.evidenceSplits
import com.absinthe.libchecker.domain.app.buildmetadata.from
import com.absinthe.libchecker.domain.app.buildmetadata.visitEvidenceSplits
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.statistics.chart.repository.KotlinVersionRepository
import com.absinthe.libchecker.utils.apk.ArtifactRevision
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

class AndroidKotlinVersionRepository(
  private val installedAppRepository: InstalledAppRepository
) : KotlinVersionRepository {
  // Fixed lock stripes coalesce scans for the same package without serializing every app.
  private val scanLocks = Array(16) { Mutex() }
  private val cache = object : LinkedHashMap<CacheKey, CachedVersion>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, CachedVersion>?): Boolean = size > 512
  }

  override suspend fun getVersion(packageName: String): String? = scanLocks[packageName.hashCode() and 15].withLock {
    val coroutineContext = currentCoroutineContext()
    coroutineContext.ensureActive()
    runCatching {
      val packageInfo = installedAppRepository.getPackageInfo(packageName) ?: return@withLock null
      val appInfo = packageInfo.applicationInfo ?: return@withLock null
      val apk = File(appInfo.sourceDir ?: return@withLock null)
      if (!apk.isFile) return@withLock null
      val splits = packageInfo.evidenceSplits(installed = true)
      val key = CacheKey(packageName, ArtifactRevision.capture(packageInfo.lastUpdateTime, listOf(apk) + splits))
      synchronized(cache) { cache[key] }?.let { return@withLock it.version }
      var readFailed = false
      val versions = PackageBuildVersions(
        loadHints = {
          val components = installedAppRepository.getPackageInfo(
            packageName,
            flags = PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or
              PackageManager.GET_RECEIVERS or PackageManager.GET_PROVIDERS or PackageManager.GET_INSTRUMENTATION,
            resolveFrozenArchiveInfo = false
          )
          if (components == null) readFailed = true
          KotlinVersionInferenceHints.from(packageInfo, components)
        },
        checkCancelled = coroutineContext::ensureActive
      )
      val failed = { readFailed = true }
      ZipFileCompat(apk).use { zip ->
        versions.readKotlin(ZipBuildInput(zip), onReadFailure = failed)
        packageInfo.visitEvidenceSplits(zip, splits, coroutineContext::ensureActive, failed) { _, split ->
          versions.readKotlin(ZipBuildInput(split), onReadFailure = failed)
        }
      }
      val version = versions.kotlin.kotlinVersion
      coroutineContext.ensureActive()
      if (!readFailed && key.revision.isCurrent()) {
        synchronized(cache) {
          cache.keys.removeAll { it.packageName == packageName && it != key }
          cache[key] = CachedVersion(version)
        }
      }
      version
    }.getOrElseRecoverable { e ->
      Timber.w(e)
      null
    }
  }

  private data class CachedVersion(val version: String?)

  private data class CacheKey(val packageName: String, val revision: ArtifactRevision)
}
