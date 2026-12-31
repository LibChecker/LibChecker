package com.absinthe.libchecker.utils.extensions

import android.os.Bundle
import android.os.Parcelable
import androidx.annotation.MainThread
import androidx.fragment.app.Fragment

@MainThread
fun <T : Fragment> T.putArguments(vararg pairs: Pair<String, Any?>): T {
  arguments = Bundle(pairs.size).apply {
    pairs.forEach { (key, value) ->
      putValue(key, value)
    }
  }
  return this
}

private fun Bundle.putValue(key: String, value: Any?) {
  when (value) {
    null -> putString(key, null)
    is String -> putString(key, value)
    is CharSequence -> putCharSequence(key, value)
    is Int -> putInt(key, value)
    is Boolean -> putBoolean(key, value)
    is Long -> putLong(key, value)
    is Parcelable -> putParcelable(key, value)
    else -> throw IllegalArgumentException("Unsupported bundle value type ${value::class.java.name} for key $key")
  }
}
