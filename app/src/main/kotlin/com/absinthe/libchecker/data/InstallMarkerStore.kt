package com.absinthe.libchecker.data

import android.content.Context
import androidx.core.content.edit
import com.absinthe.libchecker.domain.app.sync.AppListInitializationStore
import com.absinthe.libchecker.utils.harmony.HarmonyOsUtil
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class InstallMarkerStore(context: Context) : AppListInitializationStore {
  // Once stored installation-wide tags as timestamps in this preferences file.
  private val preferences = context.getSharedPreferences("PersistedMapTagLastSeenMap", Context.MODE_PRIVATE)

  enum class Marker(internal val key: String) {
    APP_LIST_INITIALIZED("FIRST_LAUNCH"),
    HARMONY_INITIALIZED("HARMONY_FIRST_INIT");

    internal fun isMarkedIn(entries: Map<String, *>): Boolean = when (val value = entries[key]) {
      is Long -> true
      is String -> value.isNotEmpty()
      else -> false
    }
  }

  private val restored = MutableStateFlow(0L)
  override val databaseRevision = restored.asStateFlow()

  // An adapter callback from the replaced database must not mark the new one initialized.
  @Synchronized
  fun onDatabaseRestored() {
    clear(Marker.APP_LIST_INITIALIZED, commit = true)
    restored.value++
  }

  override var hasInitializedList: Boolean
    get() = isMarked(Marker.APP_LIST_INITIALIZED)
    set(value) {
      if (value) mark(Marker.APP_LIST_INITIALIZED) else clear(Marker.APP_LIST_INITIALIZED)
    }

  override val needsHarmonyInitialization: Boolean
    get() = HarmonyOsUtil.isHarmonyOs() && !isMarked(Marker.HARMONY_INITIALIZED)

  override fun markHarmonyInitialized() = mark(Marker.HARMONY_INITIALIZED)

  fun isMarked(marker: Marker): Boolean = marker.isMarkedIn(preferences.all)

  fun mark(marker: Marker) {
    preferences.edit { putString(marker.key, System.currentTimeMillis().toString()) }
  }

  fun clear(marker: Marker, commit: Boolean = false) {
    preferences.edit(commit = commit) { remove(marker.key) }
  }
}
