package com.absinthe.libchecker.domain.settings.repository

interface SettingsPlatform {
  fun setApkAnalysisEnabled(enabled: Boolean): Result<Unit>
  fun requestMonitorPermission(onResult: (Boolean) -> Unit): AutoCloseable
  suspend fun logShareUri(): Result<String?>
}
