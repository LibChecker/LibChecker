package com.absinthe.libchecker

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.test.runner.AndroidJUnitRunner
import com.absinthe.libchecker.api.request.LibDetailRequest
import com.absinthe.libchecker.api.request.NetworkFailure
import com.absinthe.libchecker.domain.app.detail.ui.ApkDetailActivity
import com.absinthe.libchecker.domain.app.update.AppUpdateChannel
import com.absinthe.libchecker.domain.app.update.AppUpdateRepository
import com.absinthe.libchecker.domain.rules.CloudRulesRepository
import java.net.ProxySelector
import org.koin.core.context.GlobalContext

class CoreTestRunner : AndroidJUnitRunner() {
  private var heapProbe = false
  private var offline = false
  private var developmentPhone = false
  private var disabledActivity: ComponentName? = null

  override fun onCreate(arguments: Bundle) {
    if (arguments.containsKey("core29") || arguments.containsKey("core37")) {
      val classes = requireNotNull(arguments.getString("core${Build.VERSION.SDK_INT}"))
      arguments.putString("class", classes)
    }
    heapProbe = arguments.getString("probeHeap") == "true"
    developmentPhone = arguments.getString("developmentPhone") == "true"
    offline = arguments.getString("offline") == "true"
    if (offline && !heapProbe) {
      val listeners = listOfNotNull(arguments.getString("listener"), SlowTestListener::class.java.name)
      arguments.putString("listener", listeners.joinToString(","))
    }
    if (offline) {
      // Install before Application.onCreate and before OkHttp snapshots the default selector.
      ProxySelector.setDefault(LoopbackOnly)
    }
    super.onCreate(arguments)
  }

  override fun onStart() {
    if (!heapProbe) {
      super.onStart()
      return
    }
    // Only the disposable CI probe requests this. A system property can report
    // 512 MiB even when the app process inherited a 16 MiB heap at boot.
    finish(Activity.RESULT_OK, Bundle().apply { putLong("heapBytes", Runtime.getRuntime().maxMemory()) })
  }

  override fun callApplicationOnCreate(app: Application) {
    super.callApplicationOnCreate(app)
    if (!offline) return
    if (developmentPhone) {
      val component = ComponentName(app, ApkDetailActivity::class.java)
      if (app.packageManager.getComponentEnabledSetting(component) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
        app.packageManager.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        disabledActivity = component
      }
    }
    val koin = GlobalContext.get()
    // Opening a component sheet also requests the optional online description.
    koin.declare(LibDetailRequest { _, _, _ -> throw NetworkFailure.Http(404) })
    // Settings starts both checks automatically. Tests exercising updates inject their own responses.
    val updates = koin.get<AppUpdateRepository>()
    koin.declare<AppUpdateRepository>(object : AppUpdateRepository by updates {
      override suspend fun requestUpdateInfo(channel: AppUpdateChannel) = null
    })
    val rules = koin.get<CloudRulesRepository>()
    koin.declare<CloudRulesRepository>(object : CloudRulesRepository by rules {
      override suspend fun getVersionInfo() = null
    })
  }

  override fun finish(resultCode: Int, results: Bundle?) {
    try {
      disabledActivity?.let {
        targetContext.packageManager.setComponentEnabledSetting(it, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
      }
    } finally {
      super.finish(resultCode, results)
    }
  }
}
