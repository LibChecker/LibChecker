package com.absinthe.libchecker.data.settings

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.FileProvider
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.settings.repository.SettingsPlatform
import com.absinthe.libchecker.utils.ShizukuManager
import com.absinthe.libchecker.utils.timber.FileLoggingTree
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class AndroidSettingsPlatform(
  private val context: Context,
  private val apkAnalysisActivityClassName: String,
  private val fileLogs: FileLoggingTree
) : SettingsPlatform {
  override fun setApkAnalysisEnabled(enabled: Boolean): Result<Unit> {
    val componentState = if (enabled) {
      PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    } else {
      PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    }

    return runCatching {
      context.packageManager.setComponentEnabledSetting(
        ComponentName(context, apkAnalysisActivityClassName),
        componentState,
        PackageManager.DONT_KILL_APP
      )
    }
  }

  override fun requestMonitorPermission(onResult: (Boolean) -> Unit): AutoCloseable {
    val code = R.id.navigation_settings
    lateinit var listener: ShizukuManager.ListenerHandle
    listener = ShizukuManager.registerRequestPermissionResultListener { request, grant ->
      if (request != code) return@registerRequestPermissionResultListener
      listener.close()
      onResult(grant == PackageManager.PERMISSION_GRANTED)
    }
    try {
      ShizukuManager.requestPermission(code)
    } catch (failure: Throwable) {
      listener.close()
      throw failure
    }
    return AutoCloseable { listener.close() }
  }

  override suspend fun logShareUri(): Result<String?> = withContext(Dispatchers.IO) {
    runCatching {
      val file = fileLogs.fileForSharing() ?: return@runCatching null
      FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file).toString()
    }.onFailure { if (it is CancellationException) throw it }
  }
}
