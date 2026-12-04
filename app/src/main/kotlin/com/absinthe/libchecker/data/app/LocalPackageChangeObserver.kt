package com.absinthe.libchecker.data.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.absinthe.libchecker.domain.app.model.PackageChangeState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import timber.log.Timber

class LocalPackageChangeObserver {

  private val _packageChanges: MutableSharedFlow<PackageChangeState> = MutableSharedFlow()
  val packageChanges: SharedFlow<PackageChangeState> = _packageChanges.asSharedFlow()

  private var coroutineScope: CoroutineScope? = null
  private var onPackageChanged: ((PackageChangeState) -> Unit)? = null
  private val pendingChanges = linkedMapOf<String, PackageChangeState>()
  private var dispatchJob: Job? = null

  private val packageReceiver by lazy {
    object : BroadcastReceiver() {
      override fun onReceive(context: Context, intent: Intent?) {
        val intent = intent ?: return
        Timber.d("package receiver received: ${intent.action}, data: ${intent.data}")

        val packageName = intent.data?.encodedSchemeSpecificPart.orEmpty()
        val change = packageChangeFromBroadcast(
          intent.action,
          packageName,
          intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
        ) ?: return
        pendingChanges[packageName] = change
        if (dispatchJob?.isActive == true) return

        // Bound the wait from the first event even during a continuous batch.
        dispatchJob = coroutineScope?.launch {
          delay(PACKAGE_BATCH_WINDOW_MS)
          while (pendingChanges.isNotEmpty()) {
            val state = pendingChanges.values.first()
            pendingChanges.remove(state.packageName)
            onPackageChanged?.invoke(state)
            _packageChanges.emit(state)
          }
        }
      }
    }
  }

  fun start(
    owner: LifecycleOwner,
    onPackageChanged: (PackageChangeState) -> Unit
  ) {
    coroutineScope = owner.lifecycleScope
    this.onPackageChanged = onPackageChanged

    runCatching {
      (owner as? Context)?.let {
        val intentFilter = IntentFilter().apply {
          addAction(Intent.ACTION_PACKAGE_ADDED)
          addAction(Intent.ACTION_PACKAGE_REPLACED)
          addAction(Intent.ACTION_PACKAGE_REMOVED)
          addDataScheme("package")
        }
        ContextCompat.registerReceiver(
          it,
          packageReceiver,
          intentFilter,
          ContextCompat.RECEIVER_NOT_EXPORTED
        )
      }
    }
  }

  fun stop(owner: LifecycleOwner) {
    dispatchJob?.cancel()
    dispatchJob = null
    pendingChanges.clear()
    coroutineScope = null
    onPackageChanged = null
    runCatching {
      (owner as? Context)?.unregisterReceiver(packageReceiver)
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
