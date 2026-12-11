package com.absinthe.libchecker.domain.snapshot

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.absinthe.libchecker.database.entity.SnapshotItem

class SnapshotRead(val item: SnapshotItem, val fields: SnapshotFields? = null, val activitiesComplete: Boolean = true)

interface SnapshotItemFactory {
  fun create(packageManager: PackageManager, packageInfo: PackageInfo): SnapshotRead
}
