package com.absinthe.libchecker.data.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.absinthe.libchecker.domain.app.model.PackageChangeState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

class LocalPackageChangeObserver(
  private val context: Context,
  private val apps: AppDataSource
) {

  private val _packageChanges: MutableSharedFlow<List<PackageChangeState>> = MutableSharedFlow()
  val packageChanges: SharedFlow<List<PackageChangeState>> = _packageChanges.asSharedFlow()

  private var coroutineScope: CoroutineScope? = null
  private data class PendingChange(val change: PackageChangeState, val retriesLeft: Int = 2)

  private val pendingChanges = linkedMapOf<String, PendingChange>()
  private val pendingStates = mutableSetOf<String>()
  private var dispatchJob: Job? = null

  private val packageReceiver by lazy {
    object : BroadcastReceiver() {
      override fun onReceive(context: Context, intent: Intent?) {
        val intent = intent ?: return
        Timber.d("package receiver received: ${intent.action}, data: ${intent.data}")

        val packageName = intent.data?.encodedSchemeSpecificPart.orEmpty()
        if (intent.action == Intent.ACTION_PACKAGE_CHANGED) {
          val components = intent.getStringArrayExtra(Intent.EXTRA_CHANGED_COMPONENT_NAME_LIST)
          if (packageName.isBlank() || (!components.isNullOrEmpty() && packageName !in components)) return
          if (packageName !in pendingChanges) pendingStates.add(packageName)
        } else {
          val change = packageChangeFromBroadcast(
            intent.action,
            packageName,
            intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
          ) ?: return
          pendingStates.remove(packageName)
          pendingChanges[packageName] = PendingChange(change)
        }
        if (dispatchJob?.isActive == true) return

        // Bound the wait from the first event even during a continuous batch.
        dispatchJob = coroutineScope?.launch {
          while (pendingChanges.isNotEmpty() || pendingStates.isNotEmpty()) {
            delay(PACKAGE_BATCH_WINDOW_MS)
            val batch = pendingChanges.values.toList()
            val states = pendingStates.toSet()
            pendingChanges.clear()
            pendingStates.clear()
            if (batch.isNotEmpty()) dispatchChanges(batch)
            if (states.isNotEmpty()) withContext(Dispatchers.IO) { apps.refreshPackageStates(states) }
          }
        }
      }
    }
  }

  private suspend fun dispatchChanges(batch: List<PendingChange>) {
    val applied = withContext(Dispatchers.IO) { apps.updateApplications(batch.map { it.change }) }
    val resolved = applied.mapTo(hashSetOf()) { it.packageName }
    for (pending in batch) {
      val name = pending.change.packageName
      // A newer broadcast received during the lookup owns its own retry budget.
      if (name !in resolved && pending.retriesLeft > 0) {
        pendingChanges.putIfAbsent(name, pending.copy(retriesLeft = pending.retriesLeft - 1))
        pendingStates.remove(name)
      }
    }
    if (applied.isNotEmpty()) _packageChanges.emit(applied)
  }

  fun start(scope: CoroutineScope) {
    coroutineScope = scope
    val intentFilter = IntentFilter().apply {
      addAction(Intent.ACTION_PACKAGE_ADDED)
      addAction(Intent.ACTION_PACKAGE_REPLACED)
      addAction(Intent.ACTION_PACKAGE_REMOVED)
      addAction(Intent.ACTION_PACKAGE_CHANGED)
      addDataScheme("package")
    }
    runCatching {
      ContextCompat.registerReceiver(context, packageReceiver, intentFilter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }.onFailure { Timber.w(it, "Unable to monitor installed apps") }
  }

  fun stop() {
    dispatchJob?.cancel()
    dispatchJob = null
    pendingChanges.clear()
    pendingStates.clear()
    coroutineScope = null
    runCatching {
      context.unregisterReceiver(packageReceiver)
    }
  }
}

private const val PACKAGE_BATCH_WINDOW_MS = 120L

internal fun packageChangeFromBroadcast(action: String?, packageName: String, replacing: Boolean): PackageChangeState? {
  if (packageName.isBlank()) return null
  // During an upgrade Android sends REMOVED and ADDED before the final REPLACED.
  return when (action) {
    Intent.ACTION_PACKAGE_ADDED -> if (replacing) null else PackageChangeState.Added(packageName)
    Intent.ACTION_PACKAGE_REMOVED -> if (replacing) null else PackageChangeState.Removed(packageName)
    Intent.ACTION_PACKAGE_REPLACED -> PackageChangeState.Replaced(packageName)
    else -> null
  }
}
