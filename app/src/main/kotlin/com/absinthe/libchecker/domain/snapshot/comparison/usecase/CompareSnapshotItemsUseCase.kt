package com.absinthe.libchecker.domain.snapshot.comparison.usecase

import com.absinthe.libchecker.database.entity.SnapshotItem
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
    if (oldInfo == null && newInfo == null) {
      return null
    } else if (newInfo == null || oldInfo == null) {
      val targetInfo = newInfo ?: oldInfo!!
      val newInstalled = newInfo != null
      return SnapshotDiffItem(
        targetInfo.packageName,
        targetInfo.lastUpdatedTime,
        SnapshotDiffItem.DiffNode(targetInfo.label),
        SnapshotDiffItem.DiffNode(targetInfo.versionName),
        SnapshotDiffItem.DiffNode(targetInfo.versionCode),
        SnapshotDiffItem.DiffNode(targetInfo.abi),
        SnapshotDiffItem.DiffNode(targetInfo.targetApi),
        SnapshotDiffItem.DiffNode(targetInfo.compileSdk),
        SnapshotDiffItem.DiffNode(targetInfo.minSdk),
        SnapshotDiffItem.DiffNode(targetInfo.nativeLibs),
        SnapshotDiffItem.DiffNode(targetInfo.services),
        SnapshotDiffItem.DiffNode(targetInfo.activities),
        SnapshotDiffItem.DiffNode(targetInfo.receivers),
        SnapshotDiffItem.DiffNode(targetInfo.providers),
        SnapshotDiffItem.DiffNode(targetInfo.permissions),
        SnapshotDiffItem.DiffNode(targetInfo.metadata),
        SnapshotDiffItem.DiffNode(targetInfo.packageSize),
        SnapshotDiffItem.DiffNode(targetInfo.dexInfo),
        SnapshotDiffItem.DiffNode(targetInfo.resourcesSize),
        resourceInfoDiff = SnapshotDiffItem.DiffNode(targetInfo.resourceInfo),
        newInstalled = newInstalled,
        deleted = !newInstalled,
        isTrackItem = targetInfo.packageName in trackPackageNames,
        archivedDiff = SnapshotDiffItem.DiffNode(targetInfo.isArchived),
        activitiesIncomplete = currentRead?.activitiesComplete == false || targetInfo.activities.isBlank(),
        otherDetailsIncomplete = targetInfo.hasMissingDetails()
      ).apply {
        inspectFields(currentRead?.fields, targetInfo)
      }
    } else {
      return snapshotPairDiff(
        oldInfo,
        newInfo,
        packageName = newInfo.packageName,
        updateTime = newInfo.lastUpdatedTime,
        tracked = newInfo.packageName in trackPackageNames,
        activitiesComplete = currentRead?.activitiesComplete != false
      ).apply {
        inspectFields(currentRead?.fields)
      }
    }
  }

  private fun SnapshotDiffItem.inspectFields(fields: SnapshotFields?, single: SnapshotItem? = null) {
    fun <T : Any> compare(
      node: SnapshotDiffItem.DiffNode<String>,
      codec: SnapshotJsonLists.ListCodec<T>,
      scanned: List<T>?,
      visit: (List<T>, List<T>) -> Unit
    ) {
      // Added/removed packages have only one payload. Validate it, but never count
      // its components as differences against an imaginary empty package.
      if (single != null) {
        if (node === dexInfoDiff && !single.hasDexStats()) return
        if (node === resourceInfoDiff && !single.hasResourceStats()) return
        if (codec.readCurrent(node.old, scanned) != null) return
      } else {
        // Legacy statistics and unavailable live activities have no second value.
        if (node.new == null) return
        codec.readPair(node, scanned)?.let { (old, new) -> return visit(old, new) }
      }
      if (node === activitiesDiff) activitiesIncomplete = true else otherDetailsIncomplete = true
    }

    fun components(node: SnapshotDiffItem.DiffNode<String>, scanned: List<String>?) {
      compare(node, SnapshotJsonLists.names, scanned) { old, new ->
        if (old !== new) visitComponentSnapshotDiff(old.toSet(), new.toSet()) { status, _, _ -> record(status) }
      }
    }

    compare(nativeLibsDiff, SnapshotJsonLists.items, fields?.libraries) { old, new ->
      visitNamedSnapshotDiff(old, new, { a, b -> a.size != b.size }) { status, _, _ -> record(status) }
    }
    components(servicesDiff, fields?.services)
    components(activitiesDiff, fields?.activities)
    components(receiversDiff, fields?.receivers)
    components(providersDiff, fields?.providers)
    compare(permissionsDiff, SnapshotJsonLists.names, fields?.permissions) { old, new ->
      if (old !== new) visitSetSnapshotDiff(old.toSet(), new.toSet()) { status, _, _ -> record(status) }
    }
    compare(metadataDiff, SnapshotJsonLists.items, fields?.metadata) { old, new ->
      visitNamedSnapshotDiff(old, new, { a, b -> a.source != b.source }) { status, _, _ -> record(status) }
    }
    compare(dexInfoDiff, SnapshotJsonLists.dex, fields?.stats?.entries) { old, new ->
      if (old !== new) visitKeyedSnapshotDiff(old.associateBy(DexEntryInfo::name), new.associateBy(DexEntryInfo::name)) { status, _, _ -> record(status) }
    }
    compare(resourceInfoDiff, SnapshotJsonLists.resources, fields?.stats?.resourceEntries) { old, new ->
      val before = added + removed + changed
      if (old !== new) visitKeyedSnapshotDiff(old.associateBy(ResourceEntryInfo::name), new.associateBy(ResourceEntryInfo::name)) { status, _, _ -> record(status) }
      if (before == added + removed + changed && resourcesSizeDiff.new != null && resourcesSizeDiff.new != resourcesSizeDiff.old) changed++
    }
  }

  private fun SnapshotDiffItem.record(status: Int) {
    when (status) {
      ADDED -> added++
      REMOVED -> removed++
      CHANGED -> changed++
      MOVED -> moved++
    }
  }
}
