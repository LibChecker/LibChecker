package com.absinthe.libchecker.domain.home.presentation

enum class HomeDestination {
  APP_LIST,
  STATISTICS,
  SNAPSHOT,
  SETTINGS
}

enum class SettingsSubpage { APPEARANCE, ABOUT }

data class HomeNavigationState(
  val destination: HomeDestination = HomeDestination.APP_LIST,
  val subpage: SettingsSubpage? = null,
  val restoreSearch: Boolean = false
) {
  val showBottomNavigation get() = subpage != SettingsSubpage.ABOUT

  fun select(page: HomeDestination) = if (page == destination) this else HomeNavigationState(page)
}

// Old saved states stored the original ViewPager position. New states store destination names.
internal fun restoreHomeDestination(name: String?, legacyPage: Int?): HomeDestination {
  return HomeDestination.entries.firstOrNull { it.name == name } ?: when (legacyPage) {
    1 -> HomeDestination.STATISTICS
    2 -> HomeDestination.SNAPSHOT
    3 -> HomeDestination.SETTINGS
    else -> HomeDestination.APP_LIST
  }
}
