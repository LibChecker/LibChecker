package com.absinthe.libchecker.domain.snapshot.comparison.usecase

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
        activitiesIncomplete = currentRead?.activitiesComplete == false
      )
    } else {
      return snapshotPairDiff(
        oldInfo,
        newInfo,
        packageName = newInfo.packageName,
        updateTime = newInfo.lastUpdatedTime,
        tracked = newInfo.packageName in trackPackageNames,
        activitiesComplete = currentRead?.activitiesComplete != false
      ).apply {
        val diffIndicator = compareDiffIndicator(this, currentRead?.fields)
        added = diffIndicator.added
        removed = diffIndicator.removed
        changed = diffIndicator.changed
        moved = diffIndicator.moved
      }
    }
  }

  private fun compareDiffIndicator(item: SnapshotDiffItem, fields: SnapshotFields?): DiffIndicator {
    val native = compareNamedItems(item.nativeLibsDiff, fields?.libraries) { old, new -> old.size != new.size }
    val services = compareComponentsDiff(item.servicesDiff, fields?.services)
    val activities = compareComponentsDiff(item.activitiesDiff, fields?.activities)
    val receivers = compareComponentsDiff(item.receiversDiff, fields?.receivers)
    val providers = compareComponentsDiff(item.providersDiff, fields?.providers)
    val permissions = comparePermissionsDiff(item.permissionsDiff, fields?.permissions)
    val metadata = compareNamedItems(item.metadataDiff, fields?.metadata) { old, new -> old.source != new.source }
    val dex = compareDexDiff(item.dexInfoDiff, fields?.stats?.entries)
    val resources = compareResourceDiff(item.resourceInfoDiff, fields?.stats?.resourceEntries)

    return DiffIndicator().apply {
      added =
        native.added + services.added + activities.added + receivers.added + providers.added + permissions.added + metadata.added + dex.added + resources.added
      removed =
        native.removed + services.removed + activities.removed + receivers.removed + providers.removed + permissions.removed + metadata.removed + dex.removed + resources.removed
      changed =
        native.changed + metadata.changed + dex.changed + resources.changed
      moved =
        services.moved + activities.moved + receivers.moved + providers.moved
    }
  }

  private fun compareDexDiff(
    diffNode: SnapshotDiffItem.DiffNode<String>,
    scanned: List<DexEntryInfo>?
  ): DiffIndicator {
    val newJson = diffNode.new ?: return DiffIndicator()
    if (diffNode.old == newJson) return DiffIndicator()
    val oldByName = SnapshotJsonLists.dex.read(diffNode.old).orEmpty().associateBy(DexEntryInfo::name)
    val newByName = SnapshotJsonLists.dex.readCurrent(newJson, scanned).orEmpty().associateBy(DexEntryInfo::name)
    return DiffIndicator().apply {
      visitKeyedSnapshotDiff(oldByName, newByName) { status, _, _ -> record(status) }
    }
  }

  private fun compareResourceDiff(
    diffNode: SnapshotDiffItem.DiffNode<String>,
    scanned: List<ResourceEntryInfo>?
  ): DiffIndicator {
    val newJson = diffNode.new ?: return DiffIndicator()
    if (diffNode.old == newJson) return DiffIndicator()
    val oldByName = SnapshotJsonLists.resources.read(diffNode.old).orEmpty().associateBy(ResourceEntryInfo::name)
    val newByName = SnapshotJsonLists.resources.readCurrent(newJson, scanned).orEmpty().associateBy(ResourceEntryInfo::name)
    return DiffIndicator().apply {
      visitKeyedSnapshotDiff(oldByName, newByName) { status, _, _ -> record(status) }
    }
  }

  private fun compareComponentsDiff(diffNode: SnapshotDiffItem.DiffNode<String>, scanned: List<String>?): DiffIndicator {
    // A live query failure is unknown, not evidence that every old component disappeared.
    if (diffNode.new == null) return DiffIndicator()

    if (diffNode.old == diffNode.new) return DiffIndicator()
    val oldSet = SnapshotJsonLists.names.read(diffNode.old).orEmpty().toSet()
    val newSet = SnapshotJsonLists.names.readCurrent(diffNode.new, scanned).orEmpty().toSet()

    return DiffIndicator().apply {
      visitComponentSnapshotDiff(oldSet, newSet) { status, _, _ -> record(status) }
    }
  }

  private fun comparePermissionsDiff(node: SnapshotDiffItem.DiffNode<String>, scanned: List<String>?): DiffIndicator {
    val newList = SnapshotJsonLists.names.readCurrent(node.new, scanned) ?: return DiffIndicator(removed = Int.MAX_VALUE)
    if (node.old == node.new) return DiffIndicator()
    val old = SnapshotJsonLists.names.read(node.old).orEmpty().toSet()
    return DiffIndicator().apply {
      visitSetSnapshotDiff(old, newList.toSet()) { status, _, _ -> record(status) }
    }
  }

  private fun compareNamedItems(
    node: SnapshotDiffItem.DiffNode<String>,
    scanned: List<LibStringItem>?,
    changed: (LibStringItem, LibStringItem) -> Boolean
  ): DiffIndicator {
    val current = SnapshotJsonLists.items.readCurrent(node.new, scanned) ?: return DiffIndicator(removed = Int.MAX_VALUE)
    val previous = if (node.old == node.new) current else SnapshotJsonLists.items.read(node.old).orEmpty()
    return DiffIndicator().apply {
      visitNamedSnapshotDiff(previous, current, changed) { status, _, _ -> record(status) }
    }
  }

  private data class DiffIndicator(
    var added: Int = 0,
    var removed: Int = 0,
    var changed: Int = 0,
    var moved: Int = 0
  ) {
    fun record(status: Int) {
      when (status) {
        ADDED -> added++
        REMOVED -> removed++
        CHANGED -> changed++
        MOVED -> moved++
      }
    }
  }
}
