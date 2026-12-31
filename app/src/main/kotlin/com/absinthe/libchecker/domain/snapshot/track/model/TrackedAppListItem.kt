package com.absinthe.libchecker.domain.snapshot.track.model

import com.absinthe.libchecker.domain.snapshot.model.SnapshotPackageIconSource

data class TrackedAppListItem(
  val icon: SnapshotPackageIconSource.InstalledPackage,
  val label: String,
  val description: String,
  val switchState: Boolean = false
) {
  val packageName get() = icon.packageName
}

fun buildTrackedAppListItemDescription(
  label: CharSequence?,
  packageName: CharSequence?
): String = listOf(label, packageName)
  .mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
  .joinToString()
