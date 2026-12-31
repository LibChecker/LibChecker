package com.absinthe.libchecker.domain.snapshot.list.model

enum class SnapshotSystemProp { BUILD_ID, SECURITY_PATCH }

data class SnapshotSystemPropChange(val property: SnapshotSystemProp, val previous: String, val current: String) {
  val displayValue get() = "$previous → $current"
}

data class SnapshotSystemPropDisplayData(
  val label: String,
  val displayValue: String,
  val description: String
)

fun buildSnapshotSystemPropDisplayData(
  label: String,
  displayValue: String
): SnapshotSystemPropDisplayData {
  return SnapshotSystemPropDisplayData(
    label = label,
    displayValue = displayValue,
    description = listOf(label, displayValue)
      .mapNotNull { it.trim().takeIf(String::isNotEmpty) }
      .joinToString()
  )
}
