package com.absinthe.libchecker.domain.app.detail.presentation

import android.content.pm.PackageInfo
import android.net.Uri
import android.os.Bundle
import com.absinthe.libchecker.domain.app.detail.action.AppPackageShareAction
import com.absinthe.libchecker.domain.app.detail.action.PackageShareCache
import com.absinthe.libchecker.domain.app.detail.model.LibStringItem
import java.io.Closeable
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import timber.log.Timber

internal class DetailOperationState(
  private val scope: CoroutineScope,
  private val loader: DetailActionLoader
) {
  sealed interface State {
    data object Idle : State
    class Preparing : State
    class Ready(val action: AppPackageShareAction, val export: Boolean) : State
    class Awaiting(val file: File, val id: String) : State
    data object Extracting : State
    data class Extracted(val success: Boolean) : State
    data object Writing : State
    data object Exported : State
    data object Failed : State
  }

  private val mutableState = MutableStateFlow<State>(State.Idle)
  val state = mutableState.asStateFlow()
  private var preparation: Job? = null
  private var attached = false

  fun extract(info: PackageInfo, preview: Boolean, item: LibStringItem, read: Closeable?): Boolean {
    if (!mutableState.compareAndSet(State.Idle, State.Extracting)) {
      read?.close()
      return false
    }
    scope.launch {
      val result = loader.extractNativeLibrary(info, preview, item)
      result.exceptionOrNull()?.let { Timber.w(it, "Native library extraction failed") }
      mutableState.value = State.Extracted(result.isSuccess)
    }.invokeOnCompletion { read?.close() }
    return true
  }

  fun prepare(cacheDir: File, packageName: String, export: Boolean): Boolean {
    if (mutableState.value != State.Idle) return false
    val request = State.Preparing()
    mutableState.value = request
    preparation = scope.launch {
      try {
        val action = loader.prepareAppPackageShareAction(cacheDir, packageName)
        ensureActive()
        if (mutableState.value === request) mutableState.value = State.Ready(action, export)
      } catch (error: CancellationException) {
        throw error
      } catch (error: Exception) {
        if (mutableState.value === request) {
          Timber.w(error, "APK preparation failed")
          mutableState.value = State.Failed
        }
      }
    }
    return true
  }

  fun cancelPreparation() {
    val current = mutableState.value
    if (current is State.Preparing || current is State.Ready) {
      mutableState.value = State.Idle
      preparation?.cancel()
    }
  }

  // Claim before launching an external activity so a recreated collector cannot launch twice.
  fun claim(ready: State.Ready): Boolean {
    if (mutableState.value !== ready) return false
    if (ready.export) {
      val file = ready.action.shareFile.file
      awaitDestination(file, checkNotNull(file.parentFile).name)
    } else {
      mutableState.value = State.Idle
    }
    return true
  }

  private fun awaitDestination(file: File, id: String) {
    PackageShareCache.retain(id)
    mutableState.value = State.Awaiting(file, id)
  }

  fun destination(uri: Uri?) {
    val current = mutableState.value as? State.Awaiting ?: return
    if (uri == null) {
      PackageShareCache.release(current.id)
      mutableState.value = State.Idle
      return
    }
    mutableState.value = State.Writing
    scope.launch {
      try {
        loader.exportAppPackageShareFile(current.file, uri)
        mutableState.value = State.Exported
      } catch (error: CancellationException) {
        throw error
      } catch (error: Exception) {
        Timber.w(error, "APK export failed")
        mutableState.value = State.Failed
      }
    }.invokeOnCompletion { PackageShareCache.release(current.id) }
  }

  fun acknowledge(result: State): Boolean {
    if (result !is State.Extracted && result != State.Exported && result != State.Failed) return false
    return mutableState.compareAndSet(result, State.Idle)
  }

  fun save(out: Bundle) {
    when (val current = mutableState.value) {
      is State.Awaiting -> {
        out.putString(EXPORT_ID, current.id)
        out.putString(EXPORT_NAME, current.file.name)
      }

      State.Extracting, is State.Preparing, is State.Ready, State.Writing, State.Failed -> out.putBoolean(INTERRUPTED, true)

      else -> Unit
    }
  }

  fun restore(cacheDir: File, saved: Bundle?) {
    if (attached) return
    attached = true
    if (saved == null) return
    if (saved.getBoolean(INTERRUPTED)) {
      mutableState.value = State.Failed
      return
    }
    val id = saved.getString(EXPORT_ID) ?: return
    val file = runCatching {
      PackageShareCache.resolve(cacheDir, id, saved.getString(EXPORT_NAME).orEmpty())
    }.getOrNull()
    if (file == null) {
      mutableState.value = State.Failed
    } else {
      awaitDestination(file, id)
    }
  }

  fun close() {
    (mutableState.value as? State.Awaiting)?.let { PackageShareCache.release(it.id) }
    mutableState.value = State.Idle
  }

  private companion object {
    const val EXPORT_ID = "detail.export.id"
    const val EXPORT_NAME = "detail.export.name"
    const val INTERRUPTED = "detail.export.interrupted"
  }
}
