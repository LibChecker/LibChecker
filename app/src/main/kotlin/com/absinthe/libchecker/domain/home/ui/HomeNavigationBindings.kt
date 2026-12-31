package com.absinthe.libchecker.domain.home.ui

import android.content.Intent
import androidx.annotation.IdRes
import androidx.annotation.StringRes
import com.absinthe.libchecker.R
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.home.presentation.HomeDestination
import com.absinthe.libchecker.domain.home.presentation.SettingsSubpage

internal val homePages = listOf(
  HomeDestination.APP_LIST,
  HomeDestination.STATISTICS,
  HomeDestination.SNAPSHOT,
  HomeDestination.SETTINGS
)

internal val HomeDestination.pageIndex get() = homePages.indexOf(this)

@get:IdRes
internal val HomeDestination.navigationItemId: Int
  get() = when (this) {
    HomeDestination.APP_LIST -> R.id.navigation_app_list
    HomeDestination.STATISTICS -> R.id.navigation_classify
    HomeDestination.SNAPSHOT -> R.id.navigation_snapshot
    HomeDestination.SETTINGS -> R.id.navigation_settings
  }

internal fun destinationForLaunch(action: String?): HomeDestination? = when (action) {
  Constants.ACTION_APP_LIST -> HomeDestination.APP_LIST
  Constants.ACTION_STATISTICS -> HomeDestination.STATISTICS
  Constants.ACTION_SNAPSHOT -> HomeDestination.SNAPSHOT
  Intent.ACTION_APPLICATION_PREFERENCES -> HomeDestination.SETTINGS
  else -> null
}

@get:StringRes
internal val SettingsSubpage.title: Int
  get() = when (this) {
    SettingsSubpage.APPEARANCE -> R.string.pref_group_appearance
    SettingsSubpage.ABOUT -> R.string.settings_about
  }
