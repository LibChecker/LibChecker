package com.absinthe.libchecker.domain.statistics.reference.model

import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.domain.rules.RuleInfo

/** Apps whose components of [type] could be read, split by whether they contain the native library. */
data class NativeLibraryCompanion(
  val name: String,
  @LibType val type: Int,
  val rule: RuleInfo?,
  val withBoth: Set<String>,
  private val libraryApps: Set<String>,
  val componentOnly: Set<String>,
  val otherAppCount: Int
) {
  val libraryAppCount: Int get() = libraryApps.size
  val libraryOnly: Set<String> get() = libraryApps - withBoth

  // An empty control group says nothing about rarity.
  internal val shareDifference: Double?
    get() = if (otherAppCount == 0) null else withBoth.size.toDouble() / libraryAppCount - componentOnly.size.toDouble() / otherAppCount
}
