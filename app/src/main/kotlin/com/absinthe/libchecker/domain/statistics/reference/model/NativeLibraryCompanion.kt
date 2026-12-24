package com.absinthe.libchecker.domain.statistics.reference.model

import com.absinthe.libchecker.annotation.LibType
import com.absinthe.rulesbundle.Rule

/** Apps whose components of [type] could be read, split by whether they contain the native library. */
data class NativeLibraryCompanion(
  val name: String,
  @LibType val type: Int,
  val rule: Rule?,
  val withBoth: Set<String>,
  val libraryOnly: Set<String>,
  val componentOnly: Set<String>,
  val otherAppCount: Int
) {
  val libraryAppCount: Int get() = withBoth.size + libraryOnly.size

  internal val shareDifference: Double
    get() = share(withBoth.size, libraryAppCount) - share(componentOnly.size, otherAppCount)

  private fun share(count: Int, total: Int): Double = if (total == 0) 0.0 else count.toDouble() / total
}
