package com.absinthe.libchecker.data.snapshot

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.compat.PackageManagerCompat
import com.absinthe.libchecker.domain.snapshot.SNAPSHOT_COMPONENT_FLAGS
import com.absinthe.libchecker.domain.snapshot.SnapshotItemFactory
import com.absinthe.libchecker.domain.snapshot.SnapshotRead
import com.absinthe.libchecker.domain.snapshot.readSnapshotFields
import com.absinthe.libchecker.domain.snapshot.toPackageSnapshot
import com.absinthe.libchecker.utils.FreezeUtils
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.dex.DexStatsCollector
import com.absinthe.libchecker.utils.extensions.getAppName
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.extensions.isArchivedPackage

// A missing entry in a bulk result alone is not proof of removal. Unlike the
// general package lookup, don't include uninstalled packages or hide Binder errors.
internal fun findInstalledSnapshotPackage(name: String): PackageInfo? {
  val flags = if (OsUtils.atLeastV()) PackageManager.MATCH_ARCHIVED_PACKAGES else 0L
  return try {
    PackageManagerCompat.getPackageInfo(name, flags)
  } catch (_: PackageManager.NameNotFoundException) {
    null
  }
}

class AndroidSnapshotItemFactory(
  private val readActivities: (String) -> List<String> = { name ->
    PackageUtils.getComponentStringList(PackageUtils.getPackageInfo(name, PackageManager.GET_ACTIVITIES), ACTIVITY, false)
  }
) : SnapshotItemFactory {

  override fun create(packageManager: PackageManager, packageInfo: PackageInfo): SnapshotRead {
    val label = packageInfo.getAppName(packageManager).toString()
    if (packageInfo.isArchivedPackage()) return SnapshotRead(packageInfo.toPackageSnapshot(0, label))

    // Frozen apps are parsed from a local archive. Both sets of components can come from
    // one parse; ordinary installed apps keep their two size-limited Binder queries.
    val frozen = if (packageInfo.applicationInfo?.let(FreezeUtils::isAppFrozen) == true) {
      runCatching {
        val visible = PackageUtils.getPackageInfo(packageInfo.packageName, needAchieve = false)
        if (visible.applicationInfo?.let(FreezeUtils::isAppFrozen) == true) {
          PackageUtils.resolveFrozenPackageInfo(visible, SNAPSHOT_COMPONENT_FLAGS or PackageManager.GET_ACTIVITIES)
        } else {
          null
        }
      }.getOrElseRecoverable { null }
    } else {
      null
    }
    val activities = frozen?.let { PackageUtils.getComponentStringList(it, ACTIVITY, false) }
      ?: runCatching { readActivities(packageInfo.packageName) }.getOrElseRecoverable { null }
    val fields = packageInfo.readSnapshotFields(
      components = frozen ?: PackageUtils.getPackageInfo(packageInfo.packageName, SNAPSHOT_COMPONENT_FLAGS),
      activityNames = activities.orEmpty(),
      collectStats = DexStatsCollector::collectInstalled
    )
    return SnapshotRead(packageInfo.toPackageSnapshot(0, label, fields), fields, activitiesComplete = activities != null)
  }
}
