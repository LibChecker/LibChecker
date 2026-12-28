package com.absinthe.libchecker.domain.snapshot.comparison.usecase

import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.annotation.METADATA
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.PERMISSION
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.domain.app.detail.model.LibStringItem
import com.absinthe.libchecker.domain.snapshot.SnapshotFields
import com.absinthe.libchecker.domain.snapshot.SnapshotJsonLists
import com.absinthe.libchecker.domain.snapshot.SnapshotRead
import com.absinthe.libchecker.domain.snapshot.model.ADDED
import com.absinthe.libchecker.domain.snapshot.model.CHANGED
import com.absinthe.libchecker.domain.snapshot.model.MOVED
import com.absinthe.libchecker.domain.snapshot.model.REMOVED
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.utils.dex.DexEntryInfo
import com.absinthe.libchecker.utils.dex.ResourceEntryInfo

class CompareSnapshotItemsUseCase {

  operator fun invoke(oldInfo: SnapshotItem?, newInfo: SnapshotItem?, trackPackageNames: Set<String>): SnapshotDiffItem? = compare(oldInfo, newInfo, trackPackageNames, null)

  internal fun compareInstalled(oldInfo: SnapshotItem?, read: SnapshotRead?, tracked: Set<String>): SnapshotDiffItem? = compare(oldInfo, read?.item, tracked, read)

  private fun compare(
    oldInfo: SnapshotItem?,
    newInfo: SnapshotItem?,
    trackPackageNames: Set<String>,
    currentRead: SnapshotRead?
  ): SnapshotDiffItem? {
    val target = newInfo ?: oldInfo ?: return null
    val single = target.takeIf { oldInfo == null || newInfo == null }
    return snapshotPairDiff(
      oldInfo ?: target,
      if (single == null) newInfo else null,
      packageName = target.packageName,
      updateTime = target.lastUpdatedTime,
      tracked = target.packageName in trackPackageNames,
      activitiesComplete = currentRead?.activitiesComplete != false
    ).apply {
      newInstalled = oldInfo == null
      deleted = newInfo == null
      visitChanges(fields = currentRead?.fields, single = single)
    }
  }
}

internal interface SnapshotChangeSink {
  fun named(@LibType type: Int, status: Int, old: LibStringItem?, new: LibStringItem?)
  fun component(@LibType type: Int, status: Int, old: String?, new: String?)
  fun dex(status: Int, old: DexEntryInfo?, new: DexEntryInfo?, split: Boolean)
  fun resource(status: Int, old: ResourceEntryInfo?, new: ResourceEntryInfo?, split: Boolean)
  fun resourceSize(old: Long, new: Long)
}

// Counting owns the mutable summary. Detail and report readers only emit rows, never modify it.
internal fun SnapshotDiffItem.visitChanges(
  details: SnapshotChangeSink? = null,
  fields: SnapshotFields? = null,
  single: SnapshotItem? = null
) {
  fun <T : Any> pair(
    node: SnapshotDiffItem.DiffNode<String>,
    codec: SnapshotJsonLists.ListCodec<T>,
    scanned: List<T>?
  ): Pair<List<T>, List<T>>? {
    if (single != null) {
      // Validate a single payload without comparing it to an imaginary empty package.
      if (node === dexInfoDiff && !single.hasDexStats()) return null
      if (node === resourceInfoDiff && !single.hasResourceStats()) return null
      if (codec.readCurrent(node.old, scanned) != null) return null
    } else {
      if (node.new == null) return null
      codec.readPair(node, scanned)?.let { return it }
    }
    if (details == null) {
      if (node === activitiesDiff) activitiesIncomplete = true else otherDetailsIncomplete = true
    }
    return null
  }

  fun names(@LibType type: Int, node: SnapshotDiffItem.DiffNode<String>, scanned: List<String>?) {
    val (old, new) = pair(node, SnapshotJsonLists.names, scanned) ?: return
    if (old === new) return
    val emit = { status: Int, before: String?, after: String? -> details?.component(type, status, before, after) ?: record(status) }
    if (type == PERMISSION) visitSetSnapshotDiff(old.toSet(), new.toSet(), emit) else visitComponentSnapshotDiff(old.toSet(), new.toSet(), emit)
  }

  pair(nativeLibsDiff, SnapshotJsonLists.items, fields?.libraries)?.let { (old, new) ->
    visitNamedSnapshotDiff(old, new, LibStringItem::name, { a, b -> a.size != b.size }) { status, a, b -> details?.named(NATIVE, status, a, b) ?: record(status) }
  }
  names(SERVICE, servicesDiff, fields?.services)
  names(ACTIVITY, activitiesDiff, fields?.activities)
  names(RECEIVER, receiversDiff, fields?.receivers)
  names(PROVIDER, providersDiff, fields?.providers)
  names(PERMISSION, permissionsDiff, fields?.permissions)
  pair(metadataDiff, SnapshotJsonLists.items, fields?.metadata)?.let { (old, new) ->
    visitNamedSnapshotDiff(old, new, LibStringItem::name, { a, b -> a.source != b.source }) { status, a, b -> details?.named(METADATA, status, a, b) ?: record(status) }
  }
  pair(dexInfoDiff, SnapshotJsonLists.dex, fields?.stats?.entries)?.visitStats(details != null, DexEntryInfo::name) { status, a, b, split ->
    details?.dex(status, a, b, split) ?: record(status)
  }
  val resources = pair(resourceInfoDiff, SnapshotJsonLists.resources, fields?.stats?.resourceEntries)
  // A size-only legacy payload can still produce a detail row. Never infer changes from an unreadable pair.
  if (resources == null && (details == null || resourceInfoDiff.new != null)) return
  val emitted = resources?.visitStats(details != null, ResourceEntryInfo::name) { status, a, b, split ->
    details?.resource(status, a, b, split) ?: record(status)
  }
  val size = resourcesSizeDiff.new ?: return
  if (emitted != true && size != resourcesSizeDiff.old) details?.resourceSize(resourcesSizeDiff.old, size) ?: record(CHANGED)
}

private inline fun <T : Any> Pair<List<T>, List<T>>.visitStats(
  display: Boolean,
  name: (T) -> String,
  emit: (Int, T?, T?, Boolean) -> Unit
): Boolean {
  if (first === second) return false
  val old = first.associateBy(name)
  val new = second.associateBy(name)
  val split = display && (old.keys.any { it.startsWith("split:") } || new.keys.any { it.startsWith("split:") })
  var emitted = false
  visitKeyedSnapshotDiff(old, new) { status, a, b ->
    emitted = true
    emit(status, a, b, split)
  }
  return emitted
}

private fun SnapshotDiffItem.record(status: Int) {
  when (status) {
    ADDED -> added++
    REMOVED -> removed++
    CHANGED -> changed++
    MOVED -> moved++
  }
}
