package com.absinthe.libchecker.data.monitor

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.annotation.RequiresApi
import androidx.core.os.BundleCompat
import com.absinthe.libchecker.BuildConfig
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import com.absinthe.libchecker.domain.rules.ruleChanges
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.extensions.registerInternalReceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import moe.shizuku.api.BinderContainer
import org.koin.core.context.GlobalContext
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuProvider
import rikka.sui.Sui
import timber.log.Timber

internal const val QUERY = BuildConfig.APPLICATION_ID + ".monitor.QUERY"
internal const val STATUS = BuildConfig.APPLICATION_ID + ".monitor.STATUS"
private const val REFRESH = BuildConfig.APPLICATION_ID + ".monitor.REFRESH"

internal fun Context.initializeMonitorBinder() {
  connectMonitorBinder(
    Build.VERSION.SDK_INT,
    initSui = { Sui.init(packageName) },
    requestOfficial = { ShizukuProvider.requestBinderForNonProviderProcess(this) },
    listen = { changed ->
      val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = changed()
      }
      registerInternalReceiver(receiver, IntentFilter(ShizukuProvider.ACTION_BINDER_RECEIVED))
    },
    fetch = ::fetchMonitorBinder
  )
}

internal fun connectMonitorBinder(
  api: Int,
  initSui: () -> Boolean,
  requestOfficial: () -> Unit,
  listen: (() -> Unit) -> Unit,
  fetch: () -> Unit
) {
  if (initSui()) return
  if (OsUtils.atLeastT(api)) return requestOfficial()
  listen(fetch)
  fetch()
}

// Shizuku 13.1.5 registers an unprotected receiver before API 33. Treat the
// broadcast only as a signal and get the Binder from our own protected provider.
@SuppressLint("RestrictedApi")
private fun Context.fetchMonitorBinder() {
  val uri = Uri.parse("content://$packageName.shizuku")
  val reply = runCatching {
    contentResolver.call(uri, ShizukuProvider.METHOD_GET_BINDER, null, Bundle())
  }.getOrNull() ?: return
  reply.classLoader = BinderContainer::class.java.classLoader
  val container = BundleCompat.getParcelable(reply, "moe.shizuku.privileged.api.intent.extra.BINDER", BinderContainer::class.java)
  container?.binder?.let { Shizuku.onBinderReceived(it, packageName) }
}

internal fun Context.reportMonitorState(status: Int?) {
  sendBroadcast(Intent(STATUS).setPackage(packageName).putExtra(STATUS, status ?: 0))
}

internal fun Context.listenForMonitorRequests(report: () -> Unit, update: () -> Unit, screenChanged: () -> Unit): BroadcastReceiver {
  val receiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
      when (intent.action) {
        QUERY -> report()

        REFRESH -> update()

        Intent.ACTION_SCREEN_OFF, Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT,
        Intent.ACTION_USER_BACKGROUND, Intent.ACTION_USER_FOREGROUND -> screenChanged()
      }
    }
  }
  val filter = IntentFilter(QUERY).apply {
    addAction(REFRESH)
    addAction(Intent.ACTION_SCREEN_OFF)
    addAction(Intent.ACTION_SCREEN_ON)
    addAction(Intent.ACTION_USER_PRESENT)
    addAction(Intent.ACTION_USER_BACKGROUND)
    addAction(Intent.ACTION_USER_FOREGROUND)
  }
  registerInternalReceiver(receiver, filter)
  return receiver
}

internal fun Context.observeMonitorRules(scope: CoroutineScope) {
  scope.launch {
    GlobalContext.get().get<RuleSettingsRepository>().ruleChanges.distinctUntilChanged().drop(1).collect {
      if (it.version != null) sendBroadcast(Intent(REFRESH).setPackage(packageName))
    }
  }
}

@RequiresApi(Build.VERSION_CODES.Q)
internal fun Context.requestMonitorRules(target: IBinder) {
  sendBroadcast(Intent(this, MonitorRulesReceiver::class.java).putExtras(Bundle().apply { putBinder(REFRESH, target) }))
}

// Request a one-time copy without keeping a binding to the UI process.
@RequiresApi(Build.VERSION_CODES.Q)
class MonitorRulesReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val target = IMonitorRules.Stub.asInterface(intent.extras?.getBinder(REFRESH)) ?: return
    val pending = goAsync()
    CoroutineScope(Dispatchers.IO).launch {
      try {
        val settings = GlobalContext.get().get<RuleSettingsRepository>()
        monitorSnapshot(context, settings.preferredRuleLanguage).use { target.publish(it) }
      } catch (error: Exception) {
        Timber.w(error, "Could not publish monitor rules")
      } finally {
        pending.finish()
      }
    }
  }
}
