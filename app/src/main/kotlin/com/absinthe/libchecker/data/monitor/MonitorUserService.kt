package com.absinthe.libchecker.data.monitor

import android.app.ActivityManager.RunningTaskInfo
import android.app.ActivityManagerHidden
import android.app.ActivityThread
import android.app.IActivityManager
import android.app.IActivityTaskManager
import android.app.IForegroundServiceObserver
import android.app.TaskInfoHidden
import android.app.TaskStackListener
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.TypefaceHidden
import android.hardware.display.DisplayManager
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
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
  private lateinit var client: IMonitorCallback
  private lateinit var tasks: IActivityTaskManager
  private var useDisplayFilter = OsUtils.atLeastT()
  private lateinit var activityManager: IActivityManager

  private fun nativeLoad(load: NativeLoad) {
    if (active && load.isFresh()) presentation.onNativeLoad(load)
  }

  private val refreshTask = Runnable {
    if (active) runCatching { readActivity() }.onFailure { client.onStatus(false) }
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

  override fun start(callback: IMonitorCallback, host: IBinder?, rules: SharedMemory, profiles: Array<UserHandle>) {
    val user = Binder.getCallingUid() / 100000
    worker.post {
      client = callback
      callback.asBinder().linkToDeath({
        logs.stop()
        exitProcess(0)
      }, 0)
      val catalog = readRules(rules) ?: return@post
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
          presentation = MonitorPresentation(context, user, profiles, host, callback::onTouch, ::canPublish, {
            runCatching { windows.currentAnimatorScale }.getOrDefault(1f)
          }) { client.onStatus(false) }
          presentation.update(catalog)
          worker.post {
            runCatching { listen(user) }.onFailure { callback.onStatus(false) }
          }
        }.onFailure {
          android.util.Log.e("ComponentMonitor", "Presentation failed", it)
          client.onStatus(false)
        }
      }
    }
  }

  private fun readRules(memory: SharedMemory): MonitorCatalog? = runCatching {
    memory.use { MonitorCatalog.read(it) }
  }.getOrElse {
    android.util.Log.e("ComponentMonitor", "Rules unavailable", it)
    client.onStatus(false)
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
    updateScreen()
    client.onStatus(true)
  }

  private fun systemService(name: String): IBinder = requireNotNull(SystemServiceHelper.getSystemService(name))

  @RequiresApi(Build.VERSION_CODES.TIRAMISU)
  private fun registerForegroundObserver(): Boolean {
    // AMS supplies no component class. An immediate sample resolves the
    // affected service; binder death removes the observer on session exit.
    return activityManager.registerForegroundServiceObserver(object : IForegroundServiceObserver.Stub() {
      override fun onForegroundStateChanged(serviceToken: IBinder?, packageName: String?, userId: Int, isForeground: Boolean) {
        worker.post(refreshServices)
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
    val enabled = monitorScreenActive(awake, { windows.isKeyguardLocked }, owner) { ActivityManagerHidden.getCurrentUser() }
    worker.postDelayed(checkScreen, if (awake && !enabled) SERVICE_SAMPLE_MS else 1000L)
    if (active == enabled) return
    active = enabled
    main.post { presentation.setActive(enabled) }
    worker.removeCallbacks(refreshServices)
    lastActivity = null
    maps?.foreground(null, 0)
    services.clear()
    if (active) {
      logs.start(owner)
      worker.post(refreshTask)
      if (canReadServices) worker.post(refreshServices)
    } else {
      logs.stop()
    }
  }

  private val refreshServices: Runnable = object : Runnable {
    override fun run() {
      if (!active || !canReadServices) return
      worker.removeCallbacks(this)
      runCatching { readServices() }.onSuccess {
        worker.postDelayed(this, SERVICE_SAMPLE_MS)
      }.onFailure {
        canReadServices = false
      }
    }
  }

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
    const val ACTIVITY_TYPE_HOME = 2
    const val ACTIVITY_TYPE_RECENTS = 3
    const val SERVICE_LIMIT = 512
    const val SERVICE_SAMPLE_MS = 500L
  }
}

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
