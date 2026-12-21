package com.absinthe.libchecker.services

import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.os.UserHandle
import android.view.SurfaceControl
import androidx.annotation.RequiresApi
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.data.monitor.ComponentOverlay
import com.absinthe.libchecker.data.monitor.MonitorCatalog
import com.absinthe.libchecker.data.monitor.NativeLoad
import com.absinthe.libchecker.data.monitor.NativeTimings
import com.absinthe.libchecker.data.monitor.badgeTransitionMillis
import com.absinthe.libchecker.domain.monitor.MonitorRuleResolver
import com.absinthe.libchecker.domain.monitor.NativeProcess
import com.absinthe.libchecker.domain.monitor.NativeSession
import com.absinthe.libchecker.utils.OsUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@RequiresApi(Build.VERSION_CODES.Q)
internal class MonitorPresentation(
  private val context: Context,
  private val user: Int,
  private val profiles: Array<UserHandle>,
  hostToken: IBinder?,
  private val requestTouch: (Int, Int, Int) -> Unit,
  private val canPublish: suspend () -> Boolean,
  private val animatorScale: () -> Float,
  private val fail: () -> Unit
) {
  private val scope = MainScope()
  private val overlay = ComponentOverlay(fail, ::onDismiss)
  private lateinit var resolver: MonitorRuleResolver
  private var touch = if (OsUtils.atLeastR()) BadgeTouch(context, hostToken) else null
  private var generation = 0
  private var drawing: Job? = null
  private var rendered: ComponentBadge? = null
  private var displayLayout: MonitorDisplay? = null
  private var renderedWidth = 0
  private var nextTransitionAt = 0L
  private var requested: ComponentBadge? = null
  private var active = true
  private var activityLookup: Job? = null
  private var activityTimeout: Job? = null
  private var transientTimeout: Job? = null
  private var activityMatch: ComponentBadge? = null
  private var transientMatch: ComponentBadge? = null

  private data class Event(val component: ComponentName, val user: Int, val type: Int)
  private val nativeSession = NativeSession()
  private val timings = NativeTimings()
  private var groupLoads = emptyList<NativeLoad>()
  private val reading = BadgeReading()
  private var resumeUpdates: Job? = null
  private val hold = BadgeHold()
  private var nativeDeadline = 0L
  private var transientDeadline = 0L
  private var foreground: Pair<String, Int>? = null
  private var nativeMatch: ComponentBadge? = null

  @Volatile private var nativeLoads = newLoadQueue()
  private var nativePriorityUntil = 0L
  private var nativeTimeout: Job? = null
  private val window = TransientWindow<Event>()
  private val transients = Channel<Queued<Event>>(64, BufferOverflow.DROP_OLDEST)

  init {
    overlay.prepare()
    scope.launch { collectTransients() }
    scope.launch { collectNativeLoads() }
  }

  fun update(catalog: MonitorCatalog) {
    resolver = MonitorRuleResolver(catalog, context.packageManager, user, profiles)
    reset(rulesChanged = true)
  }

  fun setActive(enabled: Boolean) {
    active = enabled
    if (!enabled) reset()
  }

  private fun reset(rulesChanged: Boolean = false) {
    // An in-flight IO batch must never drain loads from the next session.
    val previous = nativeLoads
    nativeLoads = newLoadQueue()
    previous.cancel()
    window.reset()
    foreground = null
    activityLookup?.cancel()
    activityTimeout?.cancel()
    transientTimeout?.cancel()
    nativeTimeout?.cancel()
    nativeSession.clear(rulesChanged)
    timings.clear()
    groupLoads = emptyList()
    stopReading()
    nativeMatch = null
    transientMatch = null
    activityMatch = null
    render()
  }

  fun onActivity(component: ComponentName?, userId: Int) {
    scope.launch {
      if (!active) return@launch
      val next = component?.packageName?.let { it to userId }
      if (next != foreground && (reading.pinned || resumeUpdates != null || hold.down)) {
        stopReading()
        displayLayout = null
      }
      foreground = next
      activityLookup?.cancel()
      activityLookup = scope.launch {
        activityMatch = component?.let { resolve(it, userId, ACTIVITY) }
        render()
      }
    }
  }

  fun onTransient(component: ComponentName, userId: Int, type: Int) {
    transients.trySend(window.capture(Event(component, userId, type), SystemClock.elapsedRealtime()))
  }

  fun onNativeLoad(load: NativeLoad) {
    nativeLoads.trySend(load)
  }

  fun onTiming(trace: NativeLoad, duration: Long) {
    val load = timings.complete(trace, duration) ?: return
    scope.launch {
      val badge = nativeMatch ?: return@launch
      if (!active || groupLoads.firstOrNull() !== load || badge.durationNs != null) return@launch
      nativeMatch = badge.copy(durationNs = duration)
      if (requested === badge) render()
    }
  }

  private fun onDismiss(id: Int) {
    if (id != generation) return
    val badge = rendered ?: return
    stopReading()
    drawing?.cancel()
    // A newer match may be waiting for the previous transition to finish.
    when (badge.type) {
      NATIVE -> if (nativeSession.dismiss(badge.component.packageName, badge.rule, SystemClock.elapsedRealtime())) {
        nativeTimeout?.cancel()
        nativeMatch = null
      }

      ACTIVITY -> if (activityMatch == badge) activityMatch = null

      else -> if (transientMatch == badge) {
        transientTimeout?.cancel()
        transientMatch = null
      }
    }
    requested = null
    rendered = null
    displayLayout = null
    if (OsUtils.atLeastR()) touchLayer(0, 0, id)
    render()
  }

  private suspend fun collectNativeLoads() {
    while (true) {
      val loads = nativeLoads
      val first = loads.receiveCatching().getOrNull() ?: continue
      if (!active || loads !== nativeLoads || !first.isFresh()) continue
      val batch = resolver.NativeBatch()
      val matches = withContext(Dispatchers.IO) {
        buildList {
          var load = first
          for (index in 0 until 64) {
            if (loads !== nativeLoads) break
            if (index > 0) load = loads.tryReceive().getOrNull() ?: break
            if (!load.isFresh()) continue
            try {
              val (pkg, rule) = batch.match(load.uid, load.packageHint, load.name) ?: continue
              add(Triple(load, pkg, rule))
            } catch (cancel: CancellationException) {
              throw cancel
            } catch (_: Exception) {
              // A package may disappear without invalidating the rest of this burst.
            }
          }
        }
      }
      if (!active || loads !== nativeLoads) continue
      val now = SystemClock.elapsedRealtime()
      var expires = 0L
      for ((load, pkg, rule) in matches) {
        if (!load.isFresh() || (nativeMatch?.isForeground() == true && foreground?.first != pkg)) continue
        val process = NativeProcess(load.uid, load.pid, load.started)
        val group = nativeSession.accept(process, pkg, rule, now) ?: continue
        val earlier = if (group.rules.size == 1) emptyList() else groupLoads
        groupLoads = listOf(load) + earlier
        nativeMatch = ComponentBadge(
          ComponentName(pkg, load.name),
          rule,
          NATIVE,
          load.uid / 100000,
          group.rules.drop(1),
          load.privateCopy,
          timings.select(load),
          earlier
        )
        nativePriorityUntil = group.opened + 1200
        expires = group.expires
      }
      if (expires == 0L) continue
      if (nativeMatch?.isForeground() == true && transientMatch?.isForeground() == false) {
        transientTimeout?.cancel()
        transientMatch = null
      }
      nativeDeadline = expires
      nativeTimeout?.cancel()
      nativeTimeout = scope.launch {
        if (nativePriorityUntil > now) {
          delay(nativePriorityUntil - now)
          render()
        }
        delay(expires - SystemClock.elapsedRealtime())
        nativeMatch = null
        render()
      }
      render()
    }
  }

  private suspend fun collectTransients() {
    for (queued in transients) {
      if (!active || !window.accepts(queued, SystemClock.elapsedRealtime())) continue
      val event = queued.value
      val badge = resolve(event.component, event.user, event.type) ?: continue
      if (!active || !window.accepts(queued, SystemClock.elapsedRealtime())) continue
      if (nativeMatch?.isForeground() == true && !badge.isForeground()) continue
      window.remember(queued)
      transientTimeout?.cancel()
      transientDeadline = queued.time + TRANSIENT_MS
      transientMatch = badge
      render()
      transientTimeout = scope.launch {
        delay(transientDeadline - SystemClock.elapsedRealtime())
        transientMatch = null
        render()
      }
    }
  }

  private suspend fun resolve(component: ComponentName, userId: Int, type: Int): ComponentBadge? = try {
    resolver.resolve(component, userId, type)?.let { ComponentBadge(component, it, type, userId) }
  } catch (cancel: CancellationException) {
    throw cancel
  } catch (_: Exception) {
    // A component can disappear before PackageManager resolves it.
    null
  }

  private fun ComponentBadge.isForeground() = foreground?.first == component.packageName && foreground?.second == userId

  private fun deadlineFor(match: ComponentBadge?) = when (match?.type) {
    null, ACTIVITY -> 0L
    NATIVE -> nativeDeadline
    else -> transientDeadline
  }

  private fun render(layoutChanged: Boolean = false) {
    // onDismiss renders the latest match after the swipe finishes.
    if (active && (overlay.dismissing || reading.pinned || resumeUpdates != null || hold.down)) return
    val match = when {
      !active -> null

      // Reserve the start of a native group once. Repeated services cannot push
      // it out, and later libraries cannot indefinitely postpone the service.
      nativeMatch?.isForeground() == true && SystemClock.elapsedRealtime() < nativePriorityUntil -> nativeMatch

      transientMatch?.isForeground() == true -> transientMatch

      activityMatch != null -> activityMatch

      nativeMatch?.isForeground() == true -> nativeMatch

      else -> transientMatch ?: nativeMatch
    }
    if (match != null && match == rendered) hold.reuse(deadlineFor(match))
    if (match == requested && active && !layoutChanged && (rendered == null || displayLayout != null)) return
    requested = match
    drawing?.cancel()
    drawing = scope.launch {
      try {
        val old = rendered
        // A cancelled configuration redraw leaves the old card without an input layer.
        val relayout = layoutChanged || (old != null && displayLayout == null)
        if (match != null && old == match && !relayout) return@launch
        if (!relayout && match?.durationNs != null && old == match.copy(durationNs = null)) {
          val content = checkNotNull(displayLayout).renderer.render(match, renderedWidth)
          if (!canPublish()) return@launch
          overlay.updateTiming(content, generation)
          rendered = match
          return@launch
        }
        val scale = if (active && !relayout) animatorScale() else 0f
        val switching = old != null && match != null && scale > 0f
        // Cancelled renders never enter a queue. Leave the last result readable
        // before accepting another burst of native loads.
        if (switching) delay(nextTransitionAt - SystemClock.uptimeMillis())
        val layout = if (match == null) null else displayLayout ?: MonitorDisplay(context)
        val content = if (match != null && layout != null) layout.renderer.render(match, layout.width) else null
        if (content != null && !canPublish()) return@launch
        val changes = if (old != null && match != null) match.changesFrom(old) else ComponentBadge.APP
        val id = ++generation
        val input = if (OsUtils.atLeastR()) touchLayer(content?.width ?: 0, (content?.height ?: 0) + (match?.footerHeight ?: 0), id) else null
        overlay.display(content, layout?.anchor, layout?.cardTop ?: 0, layout?.width ?: 0, scale, changes, input, id, match?.expandable == true, layout?.extraRows ?: 0)
        val width = content?.width ?: 0
        nextTransitionAt = if (switching) {
          SystemClock.uptimeMillis() + (badgeTransitionMillis(renderedWidth, width) * scale).toLong() + 140L
        } else {
          0L
        }
        if (match?.expandable == true && old?.expandable != true) {
          // Allow a tap after the drop opens, even if a service follows the load burst.
          nextTransitionAt = maxOf(nextTransitionAt, SystemClock.uptimeMillis() + (540 * scale).toLong() + 1000L)
        }
        renderedWidth = width
        displayLayout = layout
        rendered = match
        hold.reset(deadlineFor(match))
        activityTimeout?.cancel()
        activityTimeout = scope.expireUntouchableActivity(match?.type) {
          if (generation == id && activityMatch == match) {
            activityMatch = null
            render()
          }
        }
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (e: Exception) {
        android.util.Log.e("ComponentMonitor", "Cannot render badge", e)
        fail()
      }
    }
  }

  @RequiresApi(Build.VERSION_CODES.R)
  private fun touchLayer(width: Int, height: Int, id: Int): SurfaceControl? {
    val host = touch
    if (width == 0) {
      if (host != null) host.detach() else requestTouch(0, 0, id)
      return null
    }
    val layer = if (host == null) {
      null
    } else {
      runCatching {
        host.attach(width, height, { toggle(id, it) }, { down, confirmed -> press(id, down, confirmed) }) { dx, dy, vx, vy, released ->
          if (generation == id) runCatching { drag(id, dx, dy, vx, vy, released) }.onFailure { fail() }
        }
      }.onFailure {
        host.detach()
        android.util.Log.w("ComponentMonitor", "Gesture host unavailable", it)
      }.getOrNull()
    }
    if (layer == null) {
      touch = null
      requestTouch(width, height, id)
    }
    return layer
  }

  private fun stopReading() {
    if (reading.pinned) drawing?.cancel()
    hold.reset(0L)
    reading.reset()
    resumeUpdates?.cancel()
    resumeUpdates = null
  }

  fun press(id: Int, down: Boolean, confirmed: Boolean) {
    if (id != generation || !active || rendered == null || displayLayout == null) return
    val now = SystemClock.elapsedRealtime()
    if (down) {
      if (overlay.dismissing) return
      if (!confirmed) {
        // A burst can otherwise rebind the touch host before the long-press deadline.
        hold.begin()
        if (reading.canInterruptDrawing(resumeUpdates != null)) {
          drawing?.cancel()
          requested = rendered
        }
      } else if (hold.down) {
        if (!reading.pinned) {
          resumeUpdates?.cancel()
          resumeUpdates = null
        }
        hold.confirm(now)
        overlay.setHeld(true, animatorScale())
      }
      return
    }
    if (!hold.down) return
    val remaining = hold.end(now)
    if (confirmed) overlay.setHeld(false, animatorScale())
    if (reading.pinned || overlay.dismissing || resumeUpdates != null) return
    if (remaining > 0L) resumeAfter(remaining) else render()
  }

  private fun resumeAfter(millis: Long) {
    resumeUpdates = scope.launch {
      delay(millis)
      resumeUpdates = null
      nextTransitionAt = 0
      render()
    }
  }

  fun toggle(id: Int, bottomFraction: Float) {
    if (!OsUtils.atLeastR() || !active || generation != id || overlay.dismissing) return
    if (!overlay.hitsButton(bottomFraction)) return
    val badge = rendered?.takeIf { it.expandable } ?: return
    val layout = displayLayout ?: return
    hold.reset(0L)
    // Freeze the exact burst the user tapped. Detection continues behind the list.
    drawing?.cancel()
    resumeUpdates?.cancel()
    resumeUpdates = null
    requested = badge
    val expanded = reading.beginToggle()
    drawing = scope.launch {
      try {
        val rows = if (expanded) layout.renderer.details(badge, renderedWidth, timings::measured) else emptyList()
        if (!canPublish()) {
          stopReading()
          return@launch
        }
        val count = minOf(layout.extraRows, rows.size)
        val scale = animatorScale()
        if (!overlay.resize(rows, count, id, scale)) {
          // The host may have gone away while recording the rows. Never pin
          // a card that cannot receive its collapse gesture.
          stopReading()
          render(layoutChanged = true)
          return@launch
        }
        reading.applied()
        if (!expanded) {
          val wait = (360 * scale).toLong() + 350L
          hold.reuse(SystemClock.elapsedRealtime() + wait)
          resumeAfter(wait)
        }
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (e: Exception) {
        android.util.Log.e("ComponentMonitor", "Cannot resize badge", e)
        fail()
      }
    }
  }

  fun attachInput(layer: SurfaceControl, id: Int) {
    runCatching { overlay.attachInput(layer, id) }.onFailure { android.util.Log.w("ComponentMonitor", "Touch layer unavailable", it) }
  }

  fun drag(id: Int, dx: Float, dy: Float, vx: Float, vy: Float, released: Boolean) {
    overlay.drag(id, dx, dy, vx, vy, released)
    if (active && released && overlay.dismissing) drawing?.cancel()
  }

  fun configurationChanged() {
    stopReading()
    displayLayout = null
    if (OsUtils.atLeastR()) touch?.detach()
    render(layoutChanged = true)
  }

  private fun newLoadQueue() = Channel<NativeLoad>(256, BufferOverflow.DROP_OLDEST)
}

internal class BadgeReading {
  private var targetExpanded = false
  var pinned = false
    private set

  fun canInterruptDrawing(waitingToResume: Boolean) = !pinned && !waitingToResume

  fun beginToggle(): Boolean {
    // Keep content and touch-down callbacks from cancelling a pending collapse.
    // A second arrow tap can still reverse the requested direction.
    targetExpanded = !targetExpanded
    pinned = true
    return targetExpanded
  }

  fun applied() {
    pinned = targetExpanded
  }

  fun reset() {
    targetExpanded = false
    pinned = false
  }
}

// Pause only the visible card. Detection and expiration of incoming events continue.
internal class BadgeHold {
  var down = false
    private set
  private var deadline = 0L
  private var remaining = 0L

  fun reset(expires: Long) {
    deadline = expires
    down = false
    remaining = 0L
  }

  fun reuse(expires: Long) {
    // Equal content can belong to a newer event. Never shorten a paused lifetime.
    deadline = maxOf(deadline, expires)
  }

  fun begin() {
    down = true
  }

  fun confirm(now: Long) {
    remaining = (deadline - now).coerceAtLeast(0L)
  }

  fun end(now: Long): Long {
    down = false
    if (remaining > 0L) deadline = now + remaining
    return remaining.also { remaining = 0L }
  }
}

private const val TRANSIENT_MS = 3000L

// Android 10 has no touch host. Other badge types already have their own expiry.
internal fun CoroutineScope.expireUntouchableActivity(type: Int?, expire: () -> Unit): Job? {
  if (OsUtils.atLeastR() || type != ACTIVITY) return null
  return launch {
    delay(TRANSIENT_MS)
    expire()
  }
}

internal class Queued<T>(val value: T, val time: Long, val revision: Int)

internal class TransientWindow<T> {
  private val recent = mutableMapOf<T, Long>()

  @Volatile private var revision = 0

  fun capture(value: T, now: Long) = Queued(value, now, revision)

  fun reset() {
    revision++
    recent.clear()
  }

  fun accepts(event: Queued<T>, now: Long): Boolean {
    if (event.revision != revision || now - event.time !in 0L until TRANSIENT_MS) return false
    recent.entries.removeAll { now - it.value >= TRANSIENT_MS }
    return event.value !in recent
  }

  fun remember(event: Queued<T>) {
    recent[event.value] = event.time
  }
}
