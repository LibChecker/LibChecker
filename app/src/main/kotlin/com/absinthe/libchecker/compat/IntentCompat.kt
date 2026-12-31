package com.absinthe.libchecker.compat

import android.content.Intent
import android.os.Parcelable
import androidx.core.content.IntentCompat as AndroidXIntentCompat

object IntentCompat {
  inline fun <reified T : Parcelable> getParcelableExtra(intent: Intent, name: String): T? {
    return AndroidXIntentCompat.getParcelableExtra(intent, name, T::class.java)
  }
}
