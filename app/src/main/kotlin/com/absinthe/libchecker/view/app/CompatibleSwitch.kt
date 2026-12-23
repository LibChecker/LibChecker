package com.absinthe.libchecker.view.app

import android.content.Context
import androidx.appcompat.widget.SwitchCompat
import com.google.android.material.materialswitch.MaterialSwitch

internal fun createCompatibleSwitch(
  context: Context,
  material: (Context) -> MaterialSwitch = ::MaterialSwitch
): SwitchCompat = withSwitchFallback(
  material = { material(context) },
  fallback = { SwitchCompat(context) }
)

internal inline fun <T> withSwitchFallback(material: () -> T, fallback: () -> T): T = try {
  material()
} catch (error: RuntimeException) {
  // Some ROMs resolve the animated thumb's vector as an AdaptiveIconDrawable.
  // Resources may wrap the cast failure in multiple inflation exceptions.
  if (generateSequence<Throwable>(error) { it.cause }.none { it is ClassCastException }) throw error
  fallback()
}
