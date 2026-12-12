package com.absinthe.libchecker.data.app

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.absinthe.libchecker.app.SystemServices
import com.absinthe.libchecker.compat.PackageManagerCompat
import com.absinthe.libchecker.domain.app.model.PackageChangeState
import com.absinthe.libchecker.domain.app.model.PackageDisplayChange
import com.absinthe.libchecker.domain.app.model.sameInstallation
import com.absinthe.libchecker.domain.app.model.sameInstalledVersion
import com.absinthe.libchecker.domain.app.repository.PackageListLoadException
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.extensions.isArchivedPackage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber

class LocalAppDataSource(
  private val hostPackage: String? = null,
  private val readInstalledApplications: (Long) -> List<ApplicationInfo> = PackageManagerCompat::getInstalledApplications,
  private val readPackage: (String, Long) -> PackageInfo = PackageManagerCompat::getPackageInfo,
  private val readInstalledPackages: (Long) -> List<PackageInfo> = PackageManagerCompat::getInstalledPackages
) : AppDataSource {

  private val revision = MutableStateFlow(0L)
  override val applicationRevision = revision.asStateFlow()
  private val display = MutableStateFlow(PackageDisplayChange())
  override val displayChanges = display.asStateFlow()

  private class Applications(val byName: Map<String, PackageInfo>, val crossChecked: Boolean = false) {
    val list = byName.values.toList()
  }

  private class Refresh {
    var failure: PackageListLoadException? = null

    @Volatile
    var roomBaseline: Set<String> = emptySet()
  }

  // Serialize all writers so a late enumeration cannot overwrite a newer broadcast.
  // Readers can keep using the last complete snapshot while PackageManager is busy.
  private val writer = Any()

  @Volatile
  private var published: Applications? = null

  @Volatile
  private var nextRefresh = Refresh()

  private val packageFlags = if (OsUtils.atLeastV()) PackageManager.MATCH_ARCHIVED_PACKAGES else 0L
  private val lookupFlags = packageFlags or PackageManager.MATCH_UNINSTALLED_PACKAGES.toLong()
  private val apexPackageSet: Set<String> by lazy { loadApexPackageSet() }

  override fun getApplicationList(forceUpdate: Boolean): List<PackageInfo> = applications(forceUpdate).list

  override fun getApplicationMap(forceUpdate: Boolean): Map<String, PackageInfo> = applications(forceUpdate).byName

  override fun refreshApplicationMap(knownPackages: Set<String>): Map<String, PackageInfo> = applications(true, knownPackages).byName

  override fun getApplicationCount(forceUpdate: Boolean): Int = applications(forceUpdate).list.size

  override fun getRandomApplicationInfo(forceUpdate: Boolean): ApplicationInfo? = applications(forceUpdate).list.randomOrNull()?.applicationInfo

  override fun getApexPackageNames(): Set<String> = apexPackageSet

  private fun applications(forceUpdate: Boolean, knownPackages: Set<String> = emptySet()): Applications {
    // Capture before waiting. Overlapping requests share the same outcome, including
    // failure, but a request starting after completion always gets a fresh attempt.
    val refresh = nextRefresh
    if (!forceUpdate) published?.let { return it }
    // A cold scan already in PackageManager can still use a joining caller's Room rows.
    if (knownPackages.isNotEmpty()) refresh.roomBaseline = knownPackages
    return synchronized(writer) {
      if (refresh !== nextRefresh) {
        refresh.failure?.let { throw it }
        val shared = checkNotNull(published)
        // If the baseline arrived after validation, don't use an unchecked result for mass deletion.
        if (shared.crossChecked || !shared.byName.isMissingMany(knownPackages)) return@synchronized shared
      }
      val pending = nextRefresh
      try {
        publishInstalledApplications(knownPackages, pending)
      } catch (failure: PackageListLoadException) {
        // Cancellation and interruption belong to the caller. A waiting caller
        // can still perform the refresh when the original reader exits early.
        if (failure.cause is InterruptedException) throw failure
        pending.failure = failure
      }
      nextRefresh = Refresh()
      pending.failure?.let { throw it }
      checkNotNull(published)
    }
  }

  private fun publishInstalledApplications(knownPackages: Set<String>, refresh: Refresh) {
    val refreshed = runCatching {
      var candidate = visiblePackages()
      // Some devices return just system packages without throwing. Check suspicious
      // losses before exposing them to snapshot capture, comparisons or Room deletes.
      val checkInventory = (hostPackage != null && hostPackage !in candidate) ||
        candidate.isMissingMany(published?.byName?.keys.orEmpty()) ||
        candidate.isMissingMany(knownPackages.ifEmpty { refresh.roomBaseline })
      if (checkInventory) {
        val expected = readInstalledApplications(packageFlags)
          .filter { it.isVisibleInstallation() }
          .mapTo(hashSetOf()) { it.packageName }
        check(hostPackage == null || hostPackage in expected) { "Incomplete installed application enumeration" }
        if (!candidate.keys.containsAll(expected)) {
          candidate = visiblePackages()
          check(candidate.keys.containsAll(expected)) { "Incomplete installed package enumeration" }
        }
      }
      Applications(candidate, crossChecked = checkInventory)
    }.getOrElseRecoverable { e ->
      throw PackageListLoadException(e)
    }
    // The first reader may itself be scanning references. Only invalidate an existing
    // collection, and ignore fresh PackageInfo instances with identical scan inputs.
    val previous = published
    val displayNames = mutableSetOf<String>()
    var changed = previous != null && previous.byName.size != refreshed.byName.size
    if (previous != null) {
      for ((name, info) in refreshed.byName) {
        val old = previous.byName[name]
        if (info.sameInstallation(old)) continue
        changed = true
        if (old != null && info.sameInstalledVersion(old)) displayNames.add(name)
      }
    }
    published = refreshed
    if (changed) revision.value++
    if (displayNames.isNotEmpty()) display.value = PackageDisplayChange(display.value.revision + 1, displayNames)
  }

  private fun visiblePackages(): Map<String, PackageInfo> = loadApplications().filter { it.isVisiblePackageInfo() }.associateBy { it.packageName }

  private fun Map<String, PackageInfo>.isMissingMany(previous: Set<String>): Boolean {
    var missing = 0
    for (name in previous) {
      if (name !in this && ++missing > LARGE_REMOVAL_THRESHOLD) return true
    }
    return false
  }

  private fun loadApplications(): List<PackageInfo> {
    Timber.d("loadApplications start")
    val list = readInstalledPackages(packageFlags)
    Timber.d("loadApplications end, apps count: ${list.size}")
    return list
  }

  private fun PackageInfo.isVisiblePackageInfo(): Boolean {
    return isArchivedPackage() || applicationInfo?.isVisibleInstallation() == true
  }

  private fun ApplicationInfo.isVisibleInstallation(): Boolean {
    // A per-package lookup can expose a system APK path even when it isn't installed for this user.
    return flags and ApplicationInfo.FLAG_INSTALLED != 0 && (sourceDir != null || publicSourceDir != null)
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

  // State hints are not installs. Never infer removal or publish a new version from a
  // component event; a later package broadcast or full reconciliation owns that change.
  override fun refreshPackageStates(names: Set<String>) = synchronized(writer) {
    val current = published ?: return@synchronized
    val updates = mutableMapOf<String, PackageInfo>()
    for (name in names) {
      val old = current.byName[name] ?: continue
      val info = runCatching { readPackage(name, lookupFlags) }.getOrElseRecoverable { continue }
      if (info.isVisiblePackageInfo() && info.sameInstalledVersion(old) && !info.sameInstallation(old)) {
        updates[name] = info
      }
    }
    if (updates.isNotEmpty()) {
      published = Applications(current.byName + updates)
      revision.value++
      display.value = PackageDisplayChange(display.value.revision + 1, updates.keys.toSet())
    }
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
    for (change in changes) {
      val name = change.packageName
      if (change is PackageChangeState.Removed) {
        updates[name] = null
      } else {
        val info = runCatching { readPackage(name, lookupFlags) }.getOrElseRecoverable {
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

  private companion object {
    const val LARGE_REMOVAL_THRESHOLD = 30
  }
}
