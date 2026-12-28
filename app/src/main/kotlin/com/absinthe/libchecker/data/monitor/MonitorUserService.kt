package com.absinthe.libchecker.data.monitor

import android.app.ActivityManager
import android.app.ActivityManager.RunningTaskInfo
import android.app.ActivityManagerHidden
import android.app.ActivityThread
import android.app.ApplicationExitInfo
import android.app.IActivityManager
import android.app.IActivityTaskManager
import android.app.IForegroundServiceObserver
import android.app.PendingIntent
import android.app.TaskInfoHidden
import android.app.TaskStackListener
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.TypefaceHidden
import android.hardware.display.DisplayManager
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerExemptionManager
import android.os.PowerManager
import android.os.Process
import android.os.SharedMemory
import android.os.UserHandle
import android.view.Display
import android.view.IWindowManager
import android.view.SurfaceControl
import android.view.WindowManagerGlobal
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import com.absinthe.libchecker.BuildConfig
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.services.MonitorPresentation
import com.absinthe.libchecker.utils.OsUtils
import dev.rikka.tools.refine.Refine
import kotlin.system.exitProcess
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import rikka.shizuku.SystemServiceHelper

@Keep
@RequiresApi(Build.VERSION_CODES.Q)
class MonitorUserService(private val context: Context) :
  IMonitor.Stub(),
  DisplayManager.DisplayListener {
  constructor() : this(ActivityThread.currentActivityThread().systemContext.createPackageContext(BuildConfig.APPLICATION_ID, 0))

  private lateinit var presentation: MonitorPresentation
  private val windows by lazy { IWindowManager.Stub.asInterface(systemService(Context.WINDOW_SERVICE)) }
  private val displays by lazy { context.getSystemService(DisplayManager::class.java) }
  private val power by lazy { context.getSystemService(PowerManager::class.java) }

  private val main = Handler(Looper.getMainLooper())
  private val worker = Handler(HandlerThread("ComponentMonitor").apply { start() }.looper)
  private val workerDispatcher = worker.asCoroutineDispatcher()
  private val maps = if (Process.myUid() == 0) NativeMaps({ activityManager.runningAppProcesses.orEmpty() }, ::nativeLoad) else null
  private val logs = MonitorLogs(worker, maps, ::nativeLoad, { load, duration ->
    if (active) presentation.onTiming(load, duration)
  }) { event ->
    val component = ComponentName.unflattenFromString(event.name) ?: return@MonitorLogs
    if (active) presentation.onTransient(component, event.userId, event.type)
  }
  private val services = ServiceChanges<ComponentName>()
  private var lastActivity: Pair<ComponentName?, Int>? = null

  @Volatile private var active = false
  private var owner = 0
  private var canReadServices = false

  @Volatile private var client: IMonitorCallback? = null
  private var listening = false

  // The daemon may outlive its caller even before the first start transaction.
  private var recovery: Runnable? = Runnable { exitProcess(0) }.also {
    worker.postDelayed(it, 15000L)
  }
  private lateinit var tasks: IActivityTaskManager
  private var useDisplayFilter = OsUtils.atLeastT()
  private lateinit var activityManager: IActivityManager

  private fun nativeLoad(load: NativeLoad) {
    if (active && load.isFresh()) presentation.onNativeLoad(load)
  }

  private val refreshTask = Runnable {
    if (active) runCatching { readActivity() }.onFailure { report(false) }
  }

  private val taskListener = object : TaskStackListener() {
    // Description changes can precede the top activity settling. Keep a bounded
    // delay even when the system coalesces consecutive stack notifications.
    private fun refresh(delay: Long = 0) {
      if (!worker.hasCallbacks(refreshTask)) worker.postDelayed(refreshTask, delay)
    }

    override fun onTaskStackChanged() = refresh()
    override fun onTaskMovedToFront(taskInfo: RunningTaskInfo?) = refresh()
    override fun onTaskDescriptionChanged(taskInfo: RunningTaskInfo?) = refresh(32)
    override fun onTaskFocusChanged(taskId: Int, focused: Boolean) = refresh()
    override fun onTaskRemoved(taskId: Int) = refresh()
  }

  private fun report(running: Boolean) {
    try {
      client?.onStatus(running)
    } catch (_: android.os.RemoteException) {
      // The death recipient handles a disconnected foreground service.
    }
  }

  override fun start(callback: IMonitorCallback, host: IBinder?, rules: SharedMemory, profiles: Array<UserHandle>, restart: PendingIntent, monitorPid: Int) {
    val uid = Binder.getCallingUid()
    if (monitorPid <= 0 || restart.creatorUid != uid || restart.creatorPackage != BuildConfig.APPLICATION_ID) {
      rules.close()
      return
    }
    val user = uid / 100000
    // Oneway Binder calls do not carry the caller PID.
    val linkedAt = System.currentTimeMillis()
    worker.post {
      recovery?.let(worker::removeCallbacks)
      recovery = null
      client = callback
      try {
        callback.asBinder().linkToDeath({
          worker.post {
            if (client === callback) {
              client = null
              if (!listening) exitProcess(0)
              updateScreen()
              recover(monitorPid, linkedAt, restart)
            }
          }
        }, 0)
      } catch (_: android.os.RemoteException) {
        exitProcess(0)
      }
      val catalog = readRules(rules) ?: return@post
      if (listening) {
        main.post {
          presentation.update(catalog)
          worker.post {
            if (client === callback) {
              lastActivity = null
              maps?.rulesChanged()
              updateScreen()
              if (active) refreshTask.run()
              report(true)
            }
          }
        }
        return@post
      }
      main.post {
        runCatching {
          // app_process does not receive ActivityThread's application shared memory.
          if (OsUtils.atLeastBaklava()) {
            runCatching { WindowManagerGlobal.setWindowManagerServiceForSystemProcess(windows) }
              .onFailure { android.util.Log.w("ComponentMonitor", "Window manager setup unavailable", it) }
          }
          if (OsUtils.atLeastS()) {
            runCatching {
              if (TypefaceHidden.getSystemFontMap().isEmpty()) TypefaceHidden.loadPreinstalledSystemFontMap()
            }.onFailure { android.util.Log.w("ComponentMonitor", "Font map setup unavailable", it) }
          }
          // A channel tied to the settings window dies when Android reclaims the UI process.
          // Shizuku can own the input channel independently when the system allows it.
          val inputHost = if (context.checkSelfPermission("android.permission.INTERNAL_SYSTEM_WINDOW") == PackageManager.PERMISSION_GRANTED) null else host
          presentation = MonitorPresentation(context, user, profiles, inputHost, { width, height, generation ->
            try {
              client?.onTouch(width, height, generation)
            } catch (_: android.os.RemoteException) {
              // A new client will attach its own input surface.
            }
          }, ::canPublish, {
            runCatching { windows.currentAnimatorScale }.getOrDefault(1f)
          }) { report(false) }
          presentation.update(catalog)
          worker.post {
            runCatching { listen(user) }.onFailure { report(false) }
          }
        }.onFailure {
          android.util.Log.e("ComponentMonitor", "Presentation failed", it)
          report(false)
        }
      }
    }
  }

  // A shell UserService has no ActivityManager ProcessRecord, so the system
  // ignores allowances bundled with PendingIntent.send(). Request only a short
  // window for our own foreground service, never a permanent exemption.
  private fun allowRestart() {
    if (!OsUtils.atLeastS() || context.applicationInfo.uid / 100000 != owner) return
    runCatching {
      context.getSystemService(PowerExemptionManager::class.java).addToTemporaryAllowList(
        BuildConfig.APPLICATION_ID,
        PowerExemptionManager.REASON_OTHER,
        "LibChecker component monitor recovery",
        5000L
      )
    }.onFailure { android.util.Log.w("ComponentMonitor", "Temporary restart allowance unavailable", it) }
  }

  private fun recover(pid: Int, linkedAt: Long, restart: PendingIntent) {
    if (!OsUtils.atLeastR()) exitProcess(0)
    val manager = context.getSystemService(ActivityManager::class.java)
    var attempt = 0
    val retry = object : Runnable {
      override fun run() {
        if (client != null || recovery !== this) return
        if (attempt == RECOVERY_DELAYS.lastIndex) exitProcess(0)
        val info = runCatching {
          manager.getHistoricalProcessExitReasons(BuildConfig.APPLICATION_ID, pid, 1).firstOrNull()
        }.onFailure { android.util.Log.w("ComponentMonitor", "Exit history unavailable", it) }.getOrNull()
        if (info != null && matchesMonitorExit(pid, linkedAt, info.pid, info.processName, info.timestamp)) {
          if (!recoverableExit(info.reason, info.status)) exitProcess(0)
          try {
            allowRestart()
            restart.send()
          } catch (_: PendingIntent.CanceledException) {
            exitProcess(0)
          }
        }
        worker.postDelayed(this, RECOVERY_DELAYS[++attempt])
      }
    }
    recovery = retry
    worker.postDelayed(retry, RECOVERY_DELAYS.first())
  }

  private fun readRules(memory: SharedMemory): MonitorCatalog? = runCatching {
    memory.use { MonitorCatalog.read(it) }
  }.getOrElse {
    android.util.Log.e("ComponentMonitor", "Rules unavailable", it)
    report(false)
    null
  }

  override fun updateRules(rules: SharedMemory) {
    worker.post {
      val catalog = readRules(rules) ?: return@post
      main.post {
        presentation.update(catalog)
        worker.post {
          lastActivity = null
          if (active) refreshTask.run()
          maps?.rulesChanged()
        }
      }
    }
  }

  override fun touch(layer: SurfaceControl, generation: Int) {
    main.post { presentation.attachInput(layer, generation) }
  }

  override fun press(generation: Int, down: Boolean, confirmed: Boolean) {
    main.post { presentation.press(generation, down, confirmed) }
  }

  override fun toggle(generation: Int, bottomFraction: Float) {
    main.post { presentation.toggle(generation, bottomFraction) }
  }

  override fun drag(generation: Int, dx: Float, dy: Float, velocityX: Float, velocityY: Float, released: Boolean) {
    main.post { presentation.drag(generation, dx, dy, velocityX, velocityY, released) }
  }

  override fun configurationChanged() {
    main.post { if (::presentation.isInitialized) presentation.configurationChanged() }
  }

  override fun screenChanged() {
    worker.post { if (::tasks.isInitialized) updateScreen() }
  }

  // A lock or user switch may have occurred during rule lookup or bitmap rendering.
  private suspend fun canPublish(): Boolean = withContext(workerDispatcher) {
    if (active) updateScreen()
    active
  }

  private fun listen(user: Int) {
    owner = user
    displays.registerDisplayListener(this, worker)
    // UserService already runs as shell/root. Its Binder calls go directly
    // to the system; ShizukuBinderWrapper is for the unprivileged app process.
    tasks = IActivityTaskManager.Stub.asInterface(systemService("activity_task"))
    tasks.registerTaskStackListener(taskListener)
    canReadServices = runCatching {
      activityManager = IActivityManager.Stub.asInterface(systemService(Context.ACTIVITY_SERVICE))
    }.isSuccess
    if (canReadServices && OsUtils.atLeastT()) {
      runCatching { registerForegroundObserver() }.onFailure {
        // Some ROMs restrict foreground callbacks. The sampler still runs.
        android.util.Log.w("ComponentMonitor", "Foreground observer unavailable", it)
      }
    }
    listening = true
    updateScreen()
    report(true)
  }

  private fun systemService(name: String): IBinder = requireNotNull(SystemServiceHelper.getSystemService(name))

  @RequiresApi(Build.VERSION_CODES.TIRAMISU)
  private fun registerForegroundObserver(): Boolean {
    // AMS supplies no component class. An immediate sample resolves the
    // affected service; binder death removes the observer on session exit.
    return activityManager.registerForegroundServiceObserver(object : IForegroundServiceObserver.Stub() {
      override fun onForegroundStateChanged(serviceToken: IBinder?, packageName: String?, userId: Int, isForeground: Boolean) {
        serviceSamples.request()
      }
    })
  }

  override fun onDisplayAdded(id: Int) = Unit
  override fun onDisplayRemoved(id: Int) = Unit
  override fun onDisplayChanged(id: Int) {
    if (id == Display.DEFAULT_DISPLAY) updateScreen()
  }

  // Some displays enter AOD without a default-display callback. Handler delays
  // use uptime, so this fallback never wakes a suspended device.
  private val checkScreen = Runnable { updateScreen() }

  private fun updateScreen() {
    worker.removeCallbacks(checkScreen)
    val awake = power.isInteractive
    val enabled = client != null && monitorScreenActive(awake, { windows.isKeyguardLocked }, owner) { ActivityManagerHidden.getCurrentUser() }
    if (client != null) worker.postDelayed(checkScreen, if (awake && !enabled) SERVICE_SAMPLE_MS else 1000L)
    if (active == enabled) return
    active = enabled
    main.post { presentation.setActive(enabled) }
    serviceSamples.stop()
    lastActivity = null
    maps?.foreground(null, 0)
    services.clear()
    if (active) {
      logs.start(owner)
      worker.post(refreshTask)
      if (canReadServices) serviceSamples.start()
    } else {
      logs.stop()
    }
  }

  private val serviceSamples = ServiceSamples(
    post = { task, delay -> worker.postDelayed(task, delay) },
    remove = { worker.removeCallbacks(it) },
    sample = {
      runCatching { readServices() }.onFailure { canReadServices = false }.isSuccess
    }
  )

  private fun runningTasks(limit: Int): List<RunningTaskInfo> {
    if (!OsUtils.atLeastS()) return tasks.getTasks(limit)
    // Android 13 added displayId in a quarterly release without changing SDK_INT.
    if (useDisplayFilter) {
      try {
        return tasks.getTasks(limit, false, false, Display.DEFAULT_DISPLAY)
      } catch (_: NoSuchMethodError) {
        useDisplayFilter = false
      }
    }
    return tasks.getTasks(limit, false, false)
  }

  private fun readActivity() {
    val task = foregroundTask(
      query = ::runningTasks,
      onDisplay = { it.hidden.displayId == Display.DEFAULT_DISPLAY },
      focused = { !OsUtils.atLeastS() || it.hidden.isFocused }
    )
    val current = task?.topActivity to (task?.hidden?.userId ?: 0)
    if (current != lastActivity) {
      // A user switch can precede the display callback. Recheck before dispatch.
      if (current.second != owner) {
        updateScreen()
        if (!active) return
      }
      lastActivity = current
      // HOME and RECENTS can launch an app before its first task callback.
      val type = runCatching { task?.hidden?.topActivityType }.getOrNull()
      logs.foreground(type == ACTIVITY_TYPE_HOME || type == ACTIVITY_TYPE_RECENTS || task?.baseIntent?.hasCategory(Intent.CATEGORY_HOME) == true)
      maps?.foreground(nativeTarget(current.first?.packageName, current.second, owner), owner)
      presentation.onActivity(current.first, current.second)
    }
  }

  private val RunningTaskInfo.hidden: TaskInfoHidden
    get() = Refine.unsafeCast(this)

  private fun readServices() {
    for (info in activityManager.getServices(SERVICE_LIMIT, 0)) {
      if (info.pid > 0) services.add(info.service, info.uid, info.activeSince, info.foreground)
    }
    for (instance in services.finish()) {
      presentation.onTransient(instance.name, instance.uid / 100000, SERVICE)
    }
  }

  override fun destroy() {
    worker.post {
      logs.stop()
      displays.unregisterDisplayListener(this)
      try {
        if (::tasks.isInitialized) tasks.unregisterTaskStackListener(taskListener)
      } finally {
        exitProcess(0)
      }
    }
  }

  private companion object {
    val RECOVERY_DELAYS = longArrayOf(3000, 5000, 10000, 15000)
    const val ACTIVITY_TYPE_HOME = 2
    const val ACTIVITY_TYPE_RECENTS = 3
    const val SERVICE_LIMIT = 512
  }
}

internal fun matchesMonitorExit(pid: Int, linkedAt: Long, exitPid: Int, processName: String?, timestamp: Long): Boolean {
  return pid > 0 && exitPid == pid && processName == BuildConfig.APPLICATION_ID + ":monitor" && timestamp >= linkedAt
}

@RequiresApi(Build.VERSION_CODES.R)
internal fun recoverableExit(reason: Int, status: Int): Boolean = reason == ApplicationExitInfo.REASON_LOW_MEMORY ||
  (reason == ApplicationExitInfo.REASON_SIGNALED && status == 9)

// A focused first task makes the rest of the Binder parcel redundant. A secondary
// display or an unfocused window still needs the full ordered search.
internal inline fun <T : Any> foregroundTask(
  query: (Int) -> List<T>,
  onDisplay: (T) -> Boolean,
  focused: (T) -> Boolean
): T? {
  val first = query(1).firstOrNull()
  if (first != null && onDisplay(first) && focused(first)) return first
  var fallback: T? = null
  for (task in query(12)) {
    if (!onDisplay(task)) continue
    if (focused(task)) return task
    if (fallback == null) fallback = task
  }
  return fallback
}

internal inline fun monitorScreenActive(interactive: Boolean, locked: () -> Boolean, user: Int, foregroundUser: () -> Int): Boolean {
  return interactive && runCatching { !locked() && user == foregroundUser() }.getOrDefault(false)
}

internal fun nativeTarget(pkg: String?, taskUser: Int, user: Int): String? = pkg?.takeIf { taskUser == user }
