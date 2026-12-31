package com.absinthe.libchecker.domain.settings.model

data class LocalePreferenceDisplayData(
  val entries: List<LocalePreferenceEntry>,
  val summary: LocalePreferenceSummary
)

data class LocalePreferenceEntry(
  val index: Int,
  val label: String,
  val selected: Boolean
)

sealed interface LocalePreferenceSummary {
  data object FollowSystem : LocalePreferenceSummary
  data class LocaleName(val name: String) : LocalePreferenceSummary
  data object Unchanged : LocalePreferenceSummary
}

internal fun buildLocalePreferenceData(
  entries: List<CharSequence>,
  entryValues: List<CharSequence>,
  selectedTag: String?,
  displayNames: (String) -> Pair<String, String>
): LocalePreferenceDisplayData {
  val selectedIndex = entryValues.indexOfFirst { it.toString() == selectedTag }
  // The first preference is the system locale, not a language tag.
  val languages = (1 until entries.size).map { index ->
    val (nativeName, localizedName) = displayNames(entries[index].toString())
    val selected = index == selectedIndex
    LocalePreferenceEntry(index, if (selected) localizedName else "$nativeName - $localizedName", selected)
  }
  val summary = when {
    selectedTag.isNullOrEmpty() || selectedTag == "SYSTEM" -> LocalePreferenceSummary.FollowSystem
    selectedIndex in 1..languages.size -> LocalePreferenceSummary.LocaleName(languages[selectedIndex - 1].label)
    else -> LocalePreferenceSummary.Unchanged
  }
  return LocalePreferenceDisplayData(languages, summary)
}
