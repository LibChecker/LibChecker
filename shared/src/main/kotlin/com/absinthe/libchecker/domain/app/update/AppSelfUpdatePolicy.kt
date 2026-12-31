package com.absinthe.libchecker.domain.app.update

object AppSelfUpdatePolicy {

  fun isSelfUpdateEnabled(isDevVersion: Boolean): Boolean {
    return isDevVersion
  }

  fun defaultUpdateChannel(isDevVersion: Boolean): AppUpdateChannel {
    return if (isDevVersion) AppUpdateChannel.CI else AppUpdateChannel.STABLE
  }

  fun supportsUserActionNotRequiredInstall(sdkInt: Int): Boolean {
    return sdkInt >= 31
  }
}
