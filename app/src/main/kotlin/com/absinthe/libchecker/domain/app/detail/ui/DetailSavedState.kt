package com.absinthe.libchecker.domain.app.detail.ui

import android.os.Bundle
import android.os.Parcel
import android.os.Parcelable
import timber.log.Timber

// A replacement install can change R8 names even when the version code is unchanged.
internal object DetailSavedState {
  private const val KEY = "detail_state_format"
  private const val SOURCE = "detail_fallback_source"
  private const val SCHEMA = 3
  private const val HISTORY_BYTES = 96 * 1024

  fun mark(out: Bundle, installation: String, source: String?) {
    out.putString(KEY, "$SCHEMA:$installation")
    out.putString(SOURCE, source)
  }

  fun compatible(saved: Bundle?, installation: String, fallback: (String) -> Unit): Bundle? {
    if (saved == null) return null
    // Older Android versions can unpack every Parcelable even for a primitive lookup.
    val source = runCatching {
      if (saved.getString(KEY) == "$SCHEMA:$installation") return saved
      saved.getString(SOURCE)
    }.getOrElse { error ->
      if (error !is RuntimeException) throw error
      Timber.w(error, "Ignoring incompatible detail state")
      null
    }
    source?.let(fallback)
    return null
  }

  // Measure the newest suffix once. Leave room for framework, dialog and active page state.
  fun history(entries: List<AppDetailLocation>): ArrayList<AppDetailLocation> {
    val parcel = Parcel.obtain()
    return try {
      var start = entries.size
      parcel.writeInt(entries.size)
      while (start > 0) {
        parcel.writeParcelable(entries[start - 1], 0)
        if (parcel.dataSize() > HISTORY_BYTES) break
        start--
      }
      ArrayList(entries.subList(start, entries.size))
    } finally {
      parcel.recycle()
    }
  }

  fun <T : Parcelable> bounded(value: T?): T? {
    if (value == null) return null
    val parcel = Parcel.obtain()
    return try {
      parcel.writeParcelable(value, 0)
      value.takeIf { parcel.dataSize() <= 64 * 1024 }
    } finally {
      parcel.recycle()
    }
  }
}
