package com.absinthe.libchecker.services

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.LauncherApps
import android.content.res.Configuration
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.os.SharedMemory
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import com.absinthe.libchecker.BuildConfig
import com.absinthe.libchecker.R
import com.absinthe.libchecker.data.monitor.IMonitor
import com.absinthe.libchecker.data.monitor.IMonitorCallback
import com.absinthe.libchecker.data.monitor.IMonitorRules
import com.absinthe.libchecker.data.monitor.MonitorUserService
import com.absinthe.libchecker.data.monitor.QUERY
import com.absinthe.libchecker.data.monitor.STATUS
import com.absinthe.libchecker.data.monitor.listenForMonitorRequests
import com.absinthe.libchecker.data.monitor.reportMonitorState
import com.absinthe.libchecker.data.monitor.requestMonitorRules
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.ShizukuManager
import com.absinthe.libchecker.utils.extensions.registerInternalReceiver
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku
import timber.log.Timber

@RequiresApi(Build.VERSION_CODES.Q)
class ComponentMonitorService :
  Service(),
  ServiceConnection {
  private val scope = MainScope()
  private val args by lazy {
    Shizuku.UserServiceArgs(ComponentName(this, MonitorUserService::class.java))
      .daemon(true)
      .processNameSuffix("component_monitor")
      .version(BuildConfig.VERSION_CODE * 100 + 10)
  }

  private var hostToken: IBinder? = null
  private val restart by lazy {
    PendingIntent.getForegroundService(
      this,
      0,
      Intent(this, javaClass).setAction(RESTART),
      PendingIntent.FLAG_IMMUTABLE
    )
  }
  private var touch: BadgeTouch? = null
  private var remote: IMonitor? = null
  private var snapshot: SharedMemory? = null
  private var state: Int? = null
  private var timeout: Job? = null
  private var retry: Job? = null
  private var attempts = 0
  private var binding = false
  private var request = 0
  private var receiver: BroadcastReceiver? = null
  private val death = Shizuku.OnBinderDeadListener { scope.launch { disconnected() } }
  private val ready = Shizuku.OnBinderReceivedListener {
    scope.launch {
      retry?.cancel()
      retry = null
      attempts = 0
      connect()
    }
  }

  private fun publish(status: Int?) {
    if (state == status) return
    state = status
    if (status != null) startNotification(status)
    reportMonitorState(status)
  }

  override fun onBind(intent: Intent): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == STOP) {
      restart.cancel()
      stopSelf()
      return START_NOT_STICKY
    }
    if (state == null) {
      hostToken = intent?.extras?.getBinder(HOST)
      publish(R.string.component_monitor_starting)
      receiver = listenForMonitorRequests({ reportMonitorState(state) }, ::requestRules) {
        runCatching { remote?.screenChanged() }.onFailure { disconnected() }
      }
      Shizuku.addBinderDeadListener(death)
      Shizuku.addBinderReceivedListenerSticky(ready)
      requestRules()
      watchStartup()
    }
    return START_STICKY
  }

  private fun startNotification(status: Int) {
    val title = getString(R.string.component_monitor)
    val stop = PendingIntent.getService(
      this,
      0,
      Intent(this, javaClass).setAction(STOP),
      PendingIntent.FLAG_IMMUTABLE
    )
    getSystemService(NotificationManager::class.java).createNotificationChannel(
      NotificationChannel(CHANNEL, title, NotificationManager.IMPORTANCE_LOW)
    )
    startForeground(
      NOTIFICATION_ID,
      NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_logo)
        .setContentTitle(title)
        .setContentText(getString(status))
        .setOngoing(true)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .addAction(0, getString(R.string.component_monitor_stop), stop)
        .build()
    )
  }

  private fun requestRules() {
    val id = ++request
    requestMonitorRules(object : IMonitorRules.Stub() {
      override fun publish(rules: SharedMemory) {
        mainExecutor.execute {
          if (id != request || state == null) {
            rules.close()
            return@execute
          }
          snapshot?.close()
          snapshot = rules
          val service = remote
          if (service == null) connect() else runCatching { service.updateRules(rules) }.onFailure { disconnected() }
        }
      }
    })
  }

  private fun watchStartup() {
    timeout?.cancel()
    timeout = scope.launch {
      delay(10000)
      if (snapshot == null) fail() else disconnected()
    }
  }

  private fun connect() {
    if (state == null || binding || remote != null || retry != null || snapshot == null) return
    if (!Shizuku.pingBinder()) return
    if (ShizukuManager.getAvailability(12) != ShizukuManager.Availability.Available) {
      fail()
      return
    }
    binding = true
    watchStartup()
    runCatching { Shizuku.bindUserService(args, this) }.onFailure { disconnected() }
  }

  override fun onConfigurationChanged(newConfig: Configuration) {
    super.onConfigurationChanged(newConfig)
    if (OsUtils.atLeastR()) touch?.detach()
    runCatching { remote?.configurationChanged() }.onFailure { disconnected() }
  }

  override fun onServiceConnected(name: ComponentName, service: IBinder) {
    if (state == null || !binding) return
    binding = false
    val monitor = IMonitor.Stub.asInterface(service)
    remote = monitor
    val callback = object : IMonitorCallback.Stub() {
      override fun onStatus(running: Boolean) {
        scope.launch {
          if (remote !== monitor) return@launch
          timeout?.cancel()
          if (!running) {
            fail()
            return@launch
          }
          attempts = 0
          publish(R.string.component_monitor_running)
        }
      }

      override fun onTouch(width: Int, height: Int, generation: Int) {
        scope.launch {
          if (!OsUtils.atLeastR() || remote !== monitor) return@launch
          if (width == 0) {
            touch?.detach()
            return@launch
          }
          runCatching {
            val host = touch ?: BadgeTouch(this@ComponentMonitorService, hostToken).also { touch = it }
            val layer = host.attach(width, height, { bottomFraction ->
              if (remote === monitor) {
                try {
                  monitor.toggle(generation, bottomFraction)
                } catch (_: android.os.RemoteException) {
                  disconnected()
                }
              }
            }, { down, confirmed ->
              if (remote === monitor) {
                try {
                  monitor.press(generation, down, confirmed)
                } catch (_: android.os.RemoteException) {
                  disconnected()
                }
              }
            }) { dx, dy, vx, vy, released ->
              if (remote === monitor) {
                try {
                  monitor.drag(generation, dx, dy, vx, vy, released)
                } catch (_: android.os.RemoteException) {
                  disconnected()
                }
              }
            }
            if (layer != null) monitor.touch(layer, generation)
          }.onFailure {
            touch?.detach()
            Timber.w(it)
          }
        }
      }
    }
    runCatching {
      val profiles = runCatching { getSystemService(LauncherApps::class.java).profiles.toTypedArray() }.getOrDefault(emptyArray())
      monitor.start(callback, hostToken, checkNotNull(snapshot), profiles, restart, Process.myPid())
    }.onFailure { disconnected() }
  }

  override fun onServiceDisconnected(name: ComponentName) {
    if (remote != null || binding) disconnected()
  }

  private fun disconnected() {
    if (state == null || retry != null) return
    timeout?.cancel()
    release()
    publish(R.string.component_monitor_starting)
    val wait = RETRIES.getOrNull(attempts++) ?: run {
      if (Shizuku.pingBinder()) fail()
      return
    }
    retry = scope.launch {
      delay(wait)
      retry = null
      if (Shizuku.pingBinder()) connect() else disconnected()
    }
  }

  private fun release() {
    val monitor = remote
    remote = null
    val bound = binding || monitor != null
    binding = false
    if (OsUtils.atLeastR()) touch?.detach()
    if (bound) {
      try {
        Shizuku.unbindUserService(args, this, true)
      } catch (_: Exception) {
        try {
          monitor?.destroy()
        } catch (_: android.os.RemoteException) {
          // Already disconnected.
        }
      }
    }
  }

  private fun fail() {
    Toast.makeText(this, R.string.component_monitor_error, Toast.LENGTH_SHORT).show()
    stopSelf()
  }

  override fun onDestroy() {
    restart.cancel()
    scope.cancel()
    receiver?.let { unregisterReceiver(it) }
    Shizuku.removeBinderDeadListener(death)
    Shizuku.removeBinderReceivedListener(ready)
    publish(null)
    release()
    snapshot?.close()
    snapshot = null
    super.onDestroy()
  }

  companion object {
    fun status(context: Context) = callbackFlow<Int?> {
      val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
          trySend(intent.getIntExtra(STATUS, 0).takeIf { it != 0 })
        }
      }
      context.registerInternalReceiver(receiver, IntentFilter(STATUS))
      trySend(null)
      context.sendBroadcast(Intent(QUERY).setPackage(context.packageName))
      awaitClose { context.unregisterReceiver(receiver) }
    }.distinctUntilChanged()

    const val HOST = "monitorHost"
    private const val NOTIFICATION_ID = 100078
    private const val RESTART = "restart"
    private const val STOP = "stop"
    private const val CHANNEL = "component_monitor"
    private val RETRIES = longArrayOf(1000, 3000, 10000, 30000)
  }
}
