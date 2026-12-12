package com.absinthe.libchecker.domain.snapshot.detail.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotDiffsUseCase
import com.absinthe.libchecker.domain.snapshot.detail.repository.SnapshotDetailPayloadRepository
import com.absinthe.libchecker.domain.snapshot.detail.repository.SnapshotDetailTooLargeException
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.utils.Toasty
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.koin.android.ext.android.getKoin
import timber.log.Timber

internal const val EXTRA_PAYLOAD_ID = "SNAPSHOT_DETAIL_PAYLOAD_ID"

internal fun snapshotDetailIntent(context: Context, id: String, icon: Bitmap? = null): Intent {
  return Intent(context, SnapshotDetailActivity::class.java)
    .putExtra(EXTRA_PAYLOAD_ID, id)
    .apply { if (icon != null) putExtra(EXTRA_ICON, icon) }
}

internal suspend fun Context.saveSnapshotDetail(item: SnapshotDiffItem): String {
  val koin = (applicationContext as Application).getKoin()
  val payload = if (item.detailSource != null) koin.get<CompareSnapshotDiffsUseCase>().forDetail(item) else item
  val repository = koin.get<SnapshotDetailPayloadRepository>()
  return try {
    repository.save(payload)
  } catch (e: SnapshotDetailTooLargeException) {
    // Recovered text can fit the UTF-16 read budget but exceed the encoded JSON limit.
    // Keep the original incomplete flags and known changes, never retry unrelated I/O errors.
    if (payload === item) throw e
    currentCoroutineContext().ensureActive()
    repository.save(item)
  }
}

suspend fun Context.launchSnapshotDetail(owner: LifecycleOwner, item: SnapshotDiffItem, icon: Bitmap? = null) {
  runCatching {
    whileSnapshotNavigationResumed(owner.lifecycle) {
      val id = saveSnapshotDetail(item)
      startActivity(snapshotDetailIntent(this, id, icon))
    }
  }.getOrElseRecoverable { e ->
    Timber.e(e, "Failed to open snapshot detail")
    Toasty.showLong(this, R.string.toast_cant_open_app)
  }
}

internal suspend fun whileSnapshotNavigationResumed(lifecycle: Lifecycle, block: suspend () -> Unit) {
  coroutineScope {
    if (lifecycle.currentState != Lifecycle.State.RESUMED) return@coroutineScope
    val observer = LifecycleEventObserver { _, _ ->
      if (lifecycle.currentState != Lifecycle.State.RESUMED) cancel()
    }
    lifecycle.addObserver(observer)
    try {
      ensureActive()
      block()
    } finally {
      lifecycle.removeObserver(observer)
    }
  }
}
