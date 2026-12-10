package com.absinthe.libchecker.data.app

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.absinthe.libchecker.app.SystemServices
import com.absinthe.libchecker.compat.PackageManagerCompat
import com.absinthe.libchecker.domain.app.model.PackageChangeState
import com.absinthe.libchecker.domain.app.repository.PackageListLoadException
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.extensions.isArchivedPackage
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import timber.log.Timber

class LocalAppDataSource(
  private val readPackage: (String, Long) -> PackageInfo = PackageManagerCompat::getPackageInfo,
  private val readInstalledPackages: (Long) -> List<PackageInfo> = PackageManagerCompat::getInstalledPackages
) : AppDataSource {

  private val applicationsLock = ReentrantReadWriteLock()
  private val applicationMap: MutableMap<String, PackageInfo> = linkedMapOf()
  private val packageFlags = if (OsUtils.atLeastV()) PackageManager.MATCH_ARCHIVED_PACKAGES else 0L
  private var applicationListSnapshot: List<PackageInfo> = emptyList()
  private var applicationMapSnapshot: Map<String, PackageInfo> = emptyMap()
  private var applicationsLoaded: Boolean = false
  private val apexPackageSet: Set<String> by lazy { loadApexPackageSet() }

  override fun getApplicationList(forceUpdate: Boolean): List<PackageInfo> {
    ensureApplicationsLoaded(forceUpdate)
    return applicationsLock.read {
      applicationListSnapshot
    }
  }

  override fun getApplicationMap(forceUpdate: Boolean): Map<String, PackageInfo> {
    ensureApplicationsLoaded(forceUpdate)
    return applicationsLock.read {
      applicationMapSnapshot
    }
  }

  override fun getApplicationCount(forceUpdate: Boolean): Int {
    ensureApplicationsLoaded(forceUpdate)
    return applicationsLock.read {
      applicationMap.size
    }
  }

  override fun getRandomApplicationInfo(forceUpdate: Boolean): ApplicationInfo? {
    ensureApplicationsLoaded(forceUpdate)
    return applicationsLock.read {
      applicationListSnapshot.randomOrNull()?.applicationInfo
    }
  }

  override fun getApexPackageNames(): Set<String> {
    return apexPackageSet
  }

  private fun ensureApplicationsLoaded(forceUpdate: Boolean = false) {
    if (!forceUpdate && applicationsLock.read { applicationsLoaded }) {
      return
    }
    applicationsLock.write {
      if (forceUpdate || !applicationsLoaded) {
        refreshApplicationsLocked()
      }
    }
  }

  private fun refreshApplicationsLocked() {
    val refreshed = runCatching {
      loadApplications()
        .filter { it.isVisiblePackageInfo() }
        .associateBy { it.packageName }
    }.getOrElseRecoverable { e ->
      throw PackageListLoadException(e)
    }
    applicationMap.clear()
    applicationMap.putAll(refreshed)
    updateSnapshotsLocked()
    applicationsLoaded = true
  }

  private fun loadApplications(): List<PackageInfo> {
    Timber.d("loadApplications start")
    val list = readInstalledPackages(packageFlags)
    Timber.d("loadApplications end, apps count: ${list.size}")
    return list
  }

  private fun PackageInfo.isVisiblePackageInfo(): Boolean {
    if (isArchivedPackage()) return true
    val info = applicationInfo ?: return false
    // A per-package lookup can expose a system APK path even when it isn't installed for this user.
    return info.flags and ApplicationInfo.FLAG_INSTALLED != 0 && (info.sourceDir != null || info.publicSourceDir != null)
  }

  /**
   * Load apex package set
   * PackageInfo#isApex is always false
   * use this method to workaround
   */
  private fun loadApexPackageSet(): Set<String> {
    if (OsUtils.atLeastQ()) {
      Timber.d("loadApexPackageSet start")
      return runCatching {
        SystemServices.packageManager.getInstalledModules(PackageManager.MATCH_ALL)
          .map { it.packageName.orEmpty() }
          .toSet()
      }.onFailure {
        Timber.e(it)
      }.onSuccess {
        Timber.d("loadApexPackageSet end, apex count: ${it.size}")
      }.getOrDefault(emptySet())
    }
    return emptySet()
  }

  override fun updateApplications(changes: List<PackageChangeState>): List<PackageChangeState> = applicationsLock.write {
    // A broadcast cannot establish the initial cache from a partial list.
    if (!applicationsLoaded) {
      try {
        refreshApplicationsLocked()
      } catch (e: PackageListLoadException) {
        Timber.w(e)
        return@write emptyList()
      }
      return@write changes.mapNotNull { change ->
        when {
          change.packageName in applicationMap -> if (change is PackageChangeState.Removed) PackageChangeState.Replaced(change.packageName) else change
          change is PackageChangeState.Removed -> change
          else -> null
        }
      }
    }

    val updates = linkedMapOf<String, PackageInfo?>()
    val unresolved = mutableSetOf<String>()
    val flags = packageFlags or PackageManager.MATCH_UNINSTALLED_PACKAGES.toLong()
    for (change in changes) {
      val name = change.packageName
      if (change is PackageChangeState.Removed) {
        updates[name] = null
      } else {
        val info = runCatching { readPackage(name, flags) }.getOrElseRecoverable {
          Timber.w(it, "Retrying package lookup with a complete list")
          null
        }
        if (info != null && info.isVisiblePackageInfo()) updates[name] = info else unresolved.add(name)
      }
    }
    // A failed lookup or an incomplete OEM enumeration is not an uninstall.
    if (unresolved.isNotEmpty()) {
      runCatching { loadApplications() }.getOrElseRecoverable {
        Timber.w(it, "Keeping cached entries for unresolved package changes")
        emptyList()
      }.forEach { info ->
        if (info.packageName in unresolved && info.isVisiblePackageInfo()) updates[info.packageName] = info
      }
    }
    if (updates.isEmpty()) return@write emptyList()
    for ((name, info) in updates) {
      if (info == null) applicationMap.remove(name) else applicationMap[name] = info
    }
    updateSnapshotsLocked()
    changes.filter { it.packageName in updates }
  }

  private fun updateSnapshotsLocked() {
    applicationListSnapshot = applicationMap.values.toList()
    applicationMapSnapshot = applicationMap.toMap()
  }
}
