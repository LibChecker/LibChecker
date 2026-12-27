package com.absinthe.libchecker.domain.snapshot

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.database.entity.SnapshotItem

class SnapshotRead(val item: SnapshotItem, val fields: SnapshotFields? = null, val activitiesComplete: Boolean = true) {
  // Empty JSON arrays are complete. A failed activity query must not become a
  // permanent empty list, even though a live comparison can display the rest.
  internal val requiredFieldsComplete get() = activitiesComplete && item.hasRequiredFields()
  internal val complete get() = requiredFieldsComplete && item.hasCompleteStats()
}

internal fun SnapshotItem.hasRequiredFields() = hasValidAbi() && hasPayload()

internal fun SnapshotItem.hasPayload() = nativeLibs.isNotEmpty() && activities.isNotEmpty() && services.isNotEmpty() && receivers.isNotEmpty() &&
  providers.isNotEmpty() && permissions.isNotEmpty() && metadata.isNotEmpty()

internal fun SnapshotItem.hasValidAbi() = isArchived || abi.toInt() != Constants.ERROR

internal fun SnapshotItem.hasCompleteStats() = hasDexStats() && hasResourceStats() && dexInfo.isNotEmpty() && resourceInfo.isNotEmpty()

interface SnapshotItemFactory {
  fun create(packageManager: PackageManager, packageInfo: PackageInfo): SnapshotRead
}
