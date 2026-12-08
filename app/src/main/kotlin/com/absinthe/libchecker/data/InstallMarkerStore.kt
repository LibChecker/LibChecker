package com.absinthe.libchecker.data

import android.content.Context
import androidx.core.content.edit

class InstallMarkerStore(context: Context) {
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

  fun isMarked(marker: Marker): Boolean = marker.isMarkedIn(preferences.all)

  fun mark(marker: Marker) {
    preferences.edit { putString(marker.key, System.currentTimeMillis().toString()) }
  }

  fun clear(marker: Marker, commit: Boolean = false) {
    preferences.edit(commit = commit) { remove(marker.key) }
  }
}
