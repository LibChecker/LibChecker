package com.absinthe.libchecker.utils.apk

import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable

/** A known foreign or duplicate split is rejected. A failed read also leaves coverage unknown. */
class ApkSelection<M> internal constructor(
  val files: List<M>,
  val splitNames: Array<String>?,
  val identitiesRead: Boolean
)

/** The first candidate is the base. Resolve duplicates in path order, then restore declaration order. */
fun <M : Comparable<M>> selectApkMembers(
  packageName: String?,
  candidates: List<M>,
  trusted: Boolean,
  checkCancelled: () -> Unit,
  readIdentity: (M) -> Map<String, String>
): ApkSelection<M> {
  checkCancelled()
  if (candidates.size < 2 || trusted) return ApkSelection(candidates, null, true)
  val base = candidates.first()
  val identity = runCatching { readIdentity(base) }.getOrElseRecoverable { emptyMap() }
  var known = identity["package"] == packageName && "split" !in identity
  val members = ApkSetIdentity(packageName, identity)
  val selected = mutableMapOf<M, String>()
  for (file in candidates.drop(1).sorted()) {
    checkCancelled()
    runCatching {
      val split = readIdentity(file)
      if (split["package"].isNullOrBlank() || split["split"].isNullOrBlank()) known = false
      if (members.accept(split)) selected[file] = split.getValue("split")
    }.getOrElseRecoverable { known = false }
  }
  val files = candidates.filterIndexed { index, file -> index == 0 || file in selected }
  return ApkSelection(files, files.drop(1).map(selected::getValue).toTypedArray(), known)
}
