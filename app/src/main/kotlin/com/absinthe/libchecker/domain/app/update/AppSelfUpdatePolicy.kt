package com.absinthe.libchecker.domain.app.update

import com.absinthe.libchecker.utils.OsUtils

object AppSelfUpdatePolicy {

  fun isSelfUpdateEnabled(isDevVersion: Boolean): Boolean {
    return isDevVersion
  }

  internal fun defaultUpdateChannel(isDevVersion: Boolean): AppUpdateChannel {
    return if (isDevVersion) AppUpdateChannel.CI else AppUpdateChannel.STABLE
  }

  fun supportsUserActionNotRequiredInstall(sdkInt: Int): Boolean {
    return OsUtils.atLeastS(sdkInt)
  }
}
