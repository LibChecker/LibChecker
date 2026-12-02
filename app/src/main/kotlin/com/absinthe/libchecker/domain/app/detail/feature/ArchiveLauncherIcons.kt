package com.absinthe.libchecker.domain.app.detail.feature

import android.content.Intent
import android.content.pm.PackageInfo
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.utils.IntentFilterUtils
import com.absinthe.libchecker.utils.ParsedComponent
import com.absinthe.libchecker.utils.apk.isMatchingApkSet
import com.absinthe.libchecker.utils.manifest.ManifestReader
import java.io.File
import kotlinx.coroutines.CancellationException

internal fun PackageInfo.archiveLauncherIconIds(checkCancelled: () -> Unit): Set<Int> {
  val app = applicationInfo ?: return emptySet()
  val basePath = app.sourceDir ?: return emptySet()
  val paths = (listOf(basePath) + app.splitSourceDirs.orEmpty()).distinct()
  val manifests = mutableListOf<Map<String, String>>()
  val components = mutableListOf<ParsedComponent>()
  try {
    for (path in paths) {
      checkCancelled()
      val bytes = ManifestReader.readManifest(File(path)) ?: return emptySet()
      if (paths.size > 1) manifests += ManifestReader.getApkIdentity(bytes)
      IntentFilterUtils.parseComponentsFromManifest(bytes).filterTo(components) { it.type == ACTIVITY }
    }
    if (paths.size > 1 && !manifests.isMatchingApkSet(packageName)) return emptySet()
  } catch (e: CancellationException) {
    throw e
  } catch (_: Exception) {
    return emptySet()
  }
  val activityIcons = components.associate { it.className to it.icon }.toMutableMap()
  // The platform parser already resolved aliases and device-specific activity icons for the base.
  for (activity in activities.orEmpty()) {
    if (activity.icon != 0) activityIcons[activity.name] = activity.icon
  }
  return buildSet {
    for (component in components) {
      val activityIcon = activityIcons[component.className]?.takeIf { it != 0 } ?: component.targetActivity?.let(activityIcons::get)
      for (filter in component.intentFilters) {
        if (Intent.ACTION_MAIN in filter.actions && Intent.CATEGORY_LAUNCHER in filter.categories) {
          val icon = filter.icon.takeIf { it != 0 } ?: activityIcon ?: 0
          if (icon != 0 && icon != app.icon) add(icon)
        }
      }
    }
  }
}
