package com.absinthe.libchecker.data.settings

import android.content.SharedPreferences
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.utils.SPDelegates
import com.absinthe.libchecker.utils.SPUtils

class PrivacyPreferences(preferences: SharedPreferences = SPUtils.sp) {
  val anonymousAnalyticsEnabled: Boolean by SPDelegates(Constants.PREF_ANONYMOUS_ANALYTICS, true, preferences)
}
