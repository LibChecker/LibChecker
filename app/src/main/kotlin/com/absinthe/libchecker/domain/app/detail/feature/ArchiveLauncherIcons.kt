package com.absinthe.libchecker.domain.app.detail.feature

import android.content.Intent
import android.content.pm.PackageInfo
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.app.ResolvedApks
import com.absinthe.libchecker.utils.IntentFilterUtils
import com.absinthe.libchecker.utils.ParsedComponent
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.manifest.ManifestReader

internal fun PackageInfo.archiveLauncherIconIds(checkCancelled: () -> Unit): Set<Int> {
  val source = AnalysisSource.Archive(this)
  return source.archiveLauncherIconIds(source.resolveApks(checkCancelled), checkCancelled)
}

internal fun AnalysisSource.archiveLauncherIconIds(
  members: ResolvedApks,
  checkCancelled: () -> Unit
): Set<Int> {
  val app = info.applicationInfo ?: return emptySet()
  if (!members.complete) return emptySet()
  val components = mutableListOf<ParsedComponent>()
  runCatching {
    for (file in members.files) {
      checkCancelled()
      val bytes = ManifestReader.readManifest(file) ?: return emptySet()
      IntentFilterUtils.parseComponentsFromManifest(bytes).filterTo(components) { it.type == ACTIVITY }
    }
    if (!members.revision.isCurrent()) return emptySet()
  }.getOrElseRecoverable { e ->
    return emptySet()
  }
  val activityIcons = components.associate { it.className to it.icon }.toMutableMap()
  // The platform parser already resolved aliases and device-specific activity icons for the base.
  for (activity in info.activities.orEmpty()) {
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
