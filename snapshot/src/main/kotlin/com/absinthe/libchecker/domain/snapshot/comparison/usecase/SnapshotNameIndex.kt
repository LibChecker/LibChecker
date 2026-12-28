package com.absinthe.libchecker.domain.snapshot.comparison.usecase

/** Preserves legacy first-name matching, even when either archive contains duplicate names. */
internal class SnapshotNameIndex<T : Any>(private val oldItems: List<T>, private val name: (T) -> String) {
  private val firstByName = oldItems.asReversed().associateBy(name)
  private val matchedCounts = mutableMapOf<String, Int>()

  fun match(name: String): T? {
    val first = firstByName[name] ?: return null
    matchedCounts[name] = (matchedCounts[name] ?: 0) + 1
    return first
  }

  fun remainingItems(): List<T> {
    val remainingMatches = matchedCounts.toMutableMap()
    return oldItems.filter { item ->
      val key = name(item)
      val count = remainingMatches[key] ?: 0
      if (count > 0) {
        remainingMatches[key] = count - 1
        false
      } else {
        true
      }
    }
  }
}
