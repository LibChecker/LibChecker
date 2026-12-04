package com.absinthe.libchecker.domain.home.presentation

import android.content.Intent
import androidx.annotation.IdRes
import androidx.annotation.StringRes
import com.absinthe.libchecker.R
import com.absinthe.libchecker.constant.Constants

enum class HomeDestination(
  val pageIndex: Int,
  @IdRes val navigationItemId: Int,
  val launchAction: String?
) {
  APP_LIST(
    pageIndex = 0,
    navigationItemId = R.id.navigation_app_list,
    launchAction = Constants.ACTION_APP_LIST
  ),

  STATISTICS(
    pageIndex = 1,
    navigationItemId = R.id.navigation_classify,
    launchAction = Constants.ACTION_STATISTICS
  ),

  SNAPSHOT(
    pageIndex = 2,
    navigationItemId = R.id.navigation_snapshot,
    launchAction = Constants.ACTION_SNAPSHOT
  ),

  SETTINGS(
    pageIndex = 3,
    navigationItemId = R.id.navigation_settings,
    launchAction = Intent.ACTION_APPLICATION_PREFERENCES
  );

  companion object {
    val pageCount: Int
      get() = entries.size

    fun requirePageIndex(pageIndex: Int): HomeDestination {
      return fromPageIndex(pageIndex) ?: error("Unknown home destination page index: $pageIndex")
    }

    fun fromPageIndex(pageIndex: Int): HomeDestination? {
      return entries.firstOrNull { it.pageIndex == pageIndex }
    }

    fun fromNavigationItemId(@IdRes itemId: Int): HomeDestination? {
      return entries.firstOrNull { it.navigationItemId == itemId }
    }

    fun fromLaunchAction(action: String?): HomeDestination? {
      return entries.firstOrNull { it.launchAction == action }
    }
  }
}

enum class SettingsSubpage(@StringRes val title: Int) {
  APPEARANCE(R.string.pref_group_appearance),
  ABOUT(R.string.settings_about)
}

data class HomeNavigationState(
  val destination: HomeDestination = HomeDestination.APP_LIST,
  val subpage: SettingsSubpage? = null,
  val restoreSearch: Boolean = false
) {
  val showBottomNavigation get() = subpage != SettingsSubpage.ABOUT

  fun select(page: HomeDestination) = if (page == destination) this else HomeNavigationState(page)
}
