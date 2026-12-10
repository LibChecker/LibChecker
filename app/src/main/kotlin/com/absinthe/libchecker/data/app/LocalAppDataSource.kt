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
import com.absinthe.libchecker.utils.extensions.getVersionCode
import com.absinthe.libchecker.utils.extensions.isArchivedPackage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber

class LocalAppDataSource(
  private val readPackage: (String, Long) -> PackageInfo = PackageManagerCompat::getPackageInfo,
  private val readInstalledPackages: (Long) -> List<PackageInfo> = PackageManagerCompat::getInstalledPackages
) : AppDataSource {

  private val revision = MutableStateFlow(0L)
  override val applicationRevision = revision.asStateFlow()

  private class Applications(val byName: Map<String, PackageInfo>) {
    val list = byName.values.toList()
  }

  private class Refresh {
    var failure: PackageListLoadException? = null
  }

  // Serialize all writers so a late enumeration cannot overwrite a newer broadcast.
  // Readers can keep using the last complete snapshot while PackageManager is busy.
  private val writer = Any()

  @Volatile
  private var published: Applications? = null

  @Volatile
  private var nextRefresh = Refresh()

  private val packageFlags = if (OsUtils.atLeastV()) PackageManager.MATCH_ARCHIVED_PACKAGES else 0L
  private val apexPackageSet: Set<String> by lazy { loadApexPackageSet() }

  override fun getApplicationList(forceUpdate: Boolean): List<PackageInfo> = applications(forceUpdate).list

  override fun getApplicationMap(forceUpdate: Boolean): Map<String, PackageInfo> = applications(forceUpdate).byName

  override fun getApplicationCount(forceUpdate: Boolean): Int = applications(forceUpdate).list.size

  override fun getRandomApplicationInfo(forceUpdate: Boolean): ApplicationInfo? = applications(forceUpdate).list.randomOrNull()?.applicationInfo

  override fun getApexPackageNames(): Set<String> = apexPackageSet

  private fun applications(forceUpdate: Boolean): Applications {
    // Capture before waiting. Overlapping requests share the same outcome, including
    // failure, but a request starting after completion always gets a fresh attempt.
    val refresh = nextRefresh
    if (!forceUpdate) published?.let { return it }
    return synchronized(writer) {
      if (refresh === nextRefresh) {
        try {
          publishInstalledApplications()
        } catch (failure: PackageListLoadException) {
          // Cancellation and interruption belong to the caller. A waiting caller
          // can still perform the refresh when the original reader exits early.
          if (failure.cause is InterruptedException) throw failure
          refresh.failure = failure
        }
        nextRefresh = Refresh()
      }
      refresh.failure?.let { throw it }
      checkNotNull(published)
    }
  }

  private fun publishInstalledApplications() {
    val refreshed = runCatching {
      loadApplications()
        .filter { it.isVisiblePackageInfo() }
        .associateBy { it.packageName }
    }.getOrElseRecoverable { e ->
      throw PackageListLoadException(e)
    }
    // The first reader may itself be scanning references. Only invalidate an existing
    // collection, and ignore fresh PackageInfo instances with identical scan inputs.
    val changed = published?.let { previous ->
      previous.byName.size != refreshed.size ||
        refreshed.any { (name, info) -> !info.sameInstallation(previous.byName[name]) }
    }
    published = Applications(refreshed)
    if (changed == true) revision.value++
  }

  private fun PackageInfo.sameInstallation(other: PackageInfo?): Boolean {
    if (other == null) return false
    val app = applicationInfo
    val old = other.applicationInfo
    return lastUpdateTime == other.lastUpdateTime && firstInstallTime == other.firstInstallTime &&
      getVersionCode() == other.getVersionCode() && isArchivedPackage() == other.isArchivedPackage() &&
      sharedUserId == other.sharedUserId && app?.flags == old?.flags && app?.enabled == old?.enabled &&
      app?.uid == old?.uid && app?.sourceDir == old?.sourceDir && app?.publicSourceDir == old?.publicSourceDir &&
      app?.splitSourceDirs.contentEquals(old?.splitSourceDirs)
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

  override fun updateApplications(changes: List<PackageChangeState>): List<PackageChangeState> = synchronized(writer) {
    // A broadcast cannot establish the initial cache from a partial list.
    val current = published
    if (current == null) {
      val initial = try {
        applications(forceUpdate = true)
      } catch (e: PackageListLoadException) {
        Timber.w(e)
        return@synchronized emptyList()
      }
      return@synchronized changes.mapNotNull { change ->
        when {
          change.packageName in initial.byName -> if (change is PackageChangeState.Removed) PackageChangeState.Replaced(change.packageName) else change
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
    if (updates.isEmpty()) return@synchronized emptyList()
    val applicationMap = current.byName.toMutableMap()
    for ((name, info) in updates) {
      if (info == null) applicationMap.remove(name) else applicationMap[name] = info
    }
    published = Applications(applicationMap)
    revision.value++
    changes.filter { it.packageName in updates }
  }
}
