package com.absinthe.libchecker.data.statistics

import android.content.SharedPreferences
import com.absinthe.libchecker.utils.JsonUtil

interface StatisticSelectionStore {
  fun getSelectedStatisticIds(): List<String>?

  fun setSelectedStatisticIds(ids: List<String>)
}

class SharedPreferencesStatisticSelectionStore(
  private val preferences: SharedPreferences
) : StatisticSelectionStore {

  override fun getSelectedStatisticIds(): List<String>? {
    val serializedIds = preferences.getString(PREFERENCE_KEY, null) ?: return null
    return runCatching { JsonUtil.json.decodeFromString<List<String>>(serializedIds) }
      .getOrNull()
      ?.distinct()
  }

  override fun setSelectedStatisticIds(ids: List<String>) {
    preferences.edit()
      .putString(PREFERENCE_KEY, JsonUtil.json.encodeToString(ids.distinct()))
      .apply()
  }

  private companion object {
    const val PREFERENCE_KEY = "selectedStatisticIdsV1"
  }
}
