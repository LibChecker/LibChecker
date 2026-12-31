package com.absinthe.libchecker.domain.app.list.presentation

sealed interface AppListLight {
  data class Install(val packageName: String) : AppListLight
  enum class Removal : AppListLight { TOP, BOTTOM }

  fun shouldPlay(returningToTop: Boolean) = !returningToTop || this == Removal.BOTTOM
}

fun appListLight(
  addedFirst: String?,
  scrolled: Boolean,
  removedPositions: List<Int>,
  visible: IntRange
): AppListLight? = when {
  visible.isEmpty() -> null
  addedFirst != null && scrolled -> AppListLight.Install(addedFirst)
  removedPositions.any { it < visible.first } -> AppListLight.Removal.TOP
  removedPositions.any { it > visible.last } -> AppListLight.Removal.BOTTOM
  else -> null
}
