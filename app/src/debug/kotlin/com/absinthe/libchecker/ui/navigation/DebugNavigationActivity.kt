package com.absinthe.libchecker.ui.navigation

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.app.detail.ui.ApkDetailActivity
import com.absinthe.libchecker.domain.app.detail.ui.AppDetailActivity
import com.absinthe.libchecker.domain.home.ui.MainActivity
import com.absinthe.libchecker.domain.snapshot.comparison.ui.ComparisonActivity
import com.absinthe.libchecker.domain.snapshot.track.ui.TrackActivity
import com.absinthe.libchecker.domain.statistics.chart.ui.ChartActivity
import com.absinthe.libchecker.domain.statistics.reference.ui.EXTRA_REF_NAME
import com.absinthe.libchecker.domain.statistics.reference.ui.EXTRA_REF_TYPE
import com.absinthe.libchecker.domain.statistics.reference.ui.LibReferenceActivity
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

private const val TOKEN = "debug_navigation_token"

class DebugNavigationActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (savedInstanceState != null) return finish()
    val extras = intent.extras
    fun string(key: String) = extras?.getString(key)
    val id = string("id") ?: UUID.randomUUID().toString()
    val validId = id.matches(Regex("[a-zA-Z0-9_.-]{1,64}"))
    // A mistyped optional value must never turn a historical comparison into a live one.
    val invalidExtra = extras?.keySet()?.any { it in ROUTE_KEYS && string(it) == null } == true
    val route = DebugRoute(
      string("page").orEmpty(),
      string("package"),
      string("tab"),
      string("item"),
      string("open"),
      string("from"),
      string("to"),
      string("upload")
    )
    if (!validId || invalidExtra || !route.valid()) {
      reportFailure(if (validId) id else "invalid", "invalid_request")
      return finish()
    }
    active?.cancel()
    lifecycleScope.launch {
      active = coroutineContext[Job]
      Timber.i("LC_NAV id=%s page=%s state=loading", id, route.page)
      try {
        val prepared = if (route.page == "snapshot") {
          withTimeoutOrNull(90000) { prepareComparison(route, id) } ?: return@launch reportFailure(id, "timeout")
        } else {
          PreparedRoute(route)
        }
        prepared.failure?.let { return@launch reportFailure(id, it) }
        val token = UUID.randomUUID().toString()
        val next = prepared.intent ?: destination(prepared.route)
        startActivity(next.putExtra(TOKEN, token))
        // Activity lifecycle dispatch runs on this same thread, after startActivity returns.
        active = observeNavigation(application, token, id, prepared.route)
      } catch (cancelled: CancellationException) {
        reportFailure(id, "superseded")
        throw cancelled
      } catch (failure: Exception) {
        Timber.w(failure)
        reportFailure(id, "load_failed")
      } finally {
        finish()
      }
    }
  }

  private fun reportFailure(id: String, reason: String) {
    Timber.i("LC_NAV id=%s state=error reason=%s", id, reason)
  }

  private fun destination(route: DebugRoute): Intent = when (route.page) {
    "detail" -> Intent(this, AppDetailActivity::class.java)
      .setAction(Intent.ACTION_SHOW_APP_INFO)
      .putExtra(Intent.EXTRA_PACKAGE_NAME, route.pkg)
      .apply {
        route.category?.let { putExtra(EXTRA_REF_TYPE, it.type) }
        route.item?.let { putExtra(EXTRA_REF_NAME, it) }
      }

    "reference" -> Intent(this, LibReferenceActivity::class.java)
      .putExtra(EXTRA_REF_TYPE, checkNotNull(route.category).type)
      .putExtra(EXTRA_REF_NAME, route.item)

    "chart" -> Intent(this, ChartActivity::class.java)

    "track" -> Intent(this, TrackActivity::class.java)

    "apk" -> Intent(Intent.ACTION_VIEW, DebugApkProvider.uri(this, checkNotNull(route.upload)), this, ApkDetailActivity::class.java)

    "history" -> Intent(this, ComparisonActivity::class.java)

    else -> Intent(this, MainActivity::class.java)
      .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
      .setAction(
        when (route.page) {
          "settings" -> Intent.ACTION_APPLICATION_PREFERENCES
          "statistics" -> Constants.ACTION_STATISTICS
          "snapshot" -> Constants.ACTION_SNAPSHOT
          else -> Constants.ACTION_APP_LIST
        }
      )
  }

  private companion object {
    val ROUTE_KEYS = setOf("id", "page", "package", "tab", "item", "open", "from", "to", "upload")
    var active: Job? = null
  }
}

// Match the new intent even when Android reuses a singleTask host.
private fun observeNavigation(app: Application, token: String, id: String, route: DebugRoute) = CoroutineScope(Dispatchers.Main.immediate).launch {
  val resumed = CompletableDeferred<FragmentActivity?>()
  val callbacks = object : Application.ActivityLifecycleCallbacks {
    override fun onActivityResumed(activity: Activity) {
      if (activity is FragmentActivity && activity.intent?.getStringExtra(TOKEN) == token) resumed.complete(activity)
    }

    override fun onActivityDestroyed(activity: Activity) {
      if (activity.intent?.getStringExtra(TOKEN) == token) resumed.complete(null)
    }

    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
  }
  val prefix = "LC_NAV id=$id page=${route.page} package=${route.pkg ?: "-"} tab=${route.tab ?: "-"}"
  val range = if (route.from == null) "" else " from=${route.from} to=${route.to ?: "live"}"
  app.registerActivityLifecycleCallbacks(callbacks)
  var result = "state=error reason=superseded"
  try {
    result = withTimeoutOrNull(90000) {
      val host = resumed.await() ?: return@withTimeoutOrNull "state=error reason=unavailable"
      host.awaitDestination(route) {
        host.intent.getStringExtra(TOKEN) == token && !host.isFinishing && host.lifecycle.currentState != Lifecycle.State.DESTROYED
      }
    } ?: "state=error reason=timeout"
  } catch (cancelled: CancellationException) {
    throw cancelled
  } catch (failure: Exception) {
    Timber.w(failure)
    result = "state=error reason=load_failed"
  } finally {
    app.unregisterActivityLifecycleCallbacks(callbacks)
    Timber.i("%s%s %s", prefix, range, result)
  }
}
