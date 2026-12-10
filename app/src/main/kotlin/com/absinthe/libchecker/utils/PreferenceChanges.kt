package com.absinthe.libchecker.utils

import android.content.SharedPreferences
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Observe persisted values, including writes from preference widgets and preference removal. */
internal fun <T> SharedPreferences.observeValues(vararg keys: String, read: () -> T): Flow<T> = callbackFlow {
  val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changed ->
    if (changed == null || changed in keys) trySend(Unit)
  }
  registerOnSharedPreferenceChangeListener(listener)
  trySend(Unit)
  awaitClose { unregisterOnSharedPreferenceChangeListener(listener) }
}.conflate().map { read() }.distinctUntilChanged()
