package com.absinthe.libchecker.data.snapshot

import android.content.SharedPreferences
import com.absinthe.libchecker.LibCheckerApp.Companion.app
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.snapshot.SnapshotBridgeAuthorization
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.SPDelegates
import com.absinthe.libchecker.utils.SPUtils
import java.util.UUID

class LocalSnapshotBridgeAuthorization(
  preferences: SharedPreferences = SPUtils.sp,
  private val installedAt: () -> Long = { PackageUtils.getPackageInfo(app.packageName).firstInstallTime }
) : SnapshotBridgeAuthorization {
  private var uuid: String by SPDelegates(Constants.PREF_UUID, "", preferences)

  @Synchronized
  override fun key(): Int {
    if (uuid.isEmpty()) uuid = UUID.randomUUID().toString()
    return (uuid.hashCode() + installedAt()).mod(90000) + 10000
  }
}
