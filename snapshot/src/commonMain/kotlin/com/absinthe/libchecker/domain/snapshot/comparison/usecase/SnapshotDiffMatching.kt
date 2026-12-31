package com.absinthe.libchecker.domain.snapshot.comparison.usecase

import com.absinthe.libchecker.domain.snapshot.model.ADDED
import com.absinthe.libchecker.domain.snapshot.model.CHANGED
import com.absinthe.libchecker.domain.snapshot.model.MOVED
import com.absinthe.libchecker.domain.snapshot.model.REMOVED

// Emit differences directly so counting does not allocate display rows or formatted text.
fun <T : Any> visitNamedSnapshotDiff(
  oldItems: List<T>,
  newItems: List<T>,
  name: (T) -> String,
  changed: (T, T) -> Boolean,
  emit: (Int, T?, T?) -> Unit
) {
  val index = SnapshotNameIndex(oldItems, name)
  val added = mutableListOf<T>()
  for (item in newItems) {
    val old = index.match(name(item))
    if (old == null) {
      added.add(item)
    } else if (changed(old, item)) {
      emit(CHANGED, old, item)
    }
  }
  index.remainingItems().forEach { emit(REMOVED, it, null) }
  added.forEach { emit(ADDED, null, it) }
}

fun visitComponentSnapshotDiff(
  oldItems: Set<String>,
  newItems: Set<String>,
  emit: (Int, String?, String?) -> Unit
) {
  // A new name matches the first removed component with that short name, even when several new names match it.
  val firstRemoved = mutableMapOf<String, String>()
  for (name in oldItems) {
    if (name in newItems) continue
    val shortName = name.substringAfterLast('.')
    if (shortName !in firstRemoved) firstRemoved[shortName] = name
  }
  val movedOld = mutableSetOf<String>()
  val added = mutableListOf<String>()
  for (name in newItems) {
    if (name in oldItems) continue
    val old = firstRemoved[name.substringAfterLast('.')]
    if (old == null) {
      added.add(name)
    } else {
      emit(MOVED, old, name)
      movedOld.add(old)
    }
  }
  for (name in oldItems) {
    if (name !in newItems && name !in movedOld) emit(REMOVED, name, null)
  }
  added.forEach { emit(ADDED, null, it) }
}

fun visitSetSnapshotDiff(
  oldItems: Set<String>,
  newItems: Set<String>,
  emit: (Int, String?, String?) -> Unit
) {
  for (item in oldItems) {
    if (item !in newItems) {
      emit(REMOVED, item, null)
    }
  }
  for (item in newItems) {
    if (item !in oldItems) {
      emit(ADDED, null, item)
    }
  }
}

inline fun <T : Any> visitKeyedSnapshotDiff(
  oldItems: Map<String, T>,
  newItems: Map<String, T>,
  emit: (Int, T?, T?) -> Unit
) {
  for ((name, item) in newItems) {
    val old = oldItems[name]
    if (old == null) {
      emit(ADDED, null, item)
    } else if (old != item) {
      emit(CHANGED, old, item)
    }
  }
  for ((name, item) in oldItems) {
    if (name !in newItems) emit(REMOVED, item, null)
  }
}
