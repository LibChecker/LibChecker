package com.absinthe.libchecker.domain.snapshot.model

import com.squareup.moshi.JsonClass
import java.io.Serializable

@JsonClass(generateAdapter = true)
data class SnapshotDiffItem(
  val packageName: String,
  val updateTime: Long,
  val labelDiff: DiffNode<String>,
  val versionNameDiff: DiffNode<String>,
  val versionCodeDiff: DiffNode<Long>,
  val abiDiff: DiffNode<Short>,
  val targetApiDiff: DiffNode<Short>,
  val compileSdkDiff: DiffNode<Short>,
  val minSdkDiff: DiffNode<Short>,
  val nativeLibsDiff: DiffNode<String>,
  val servicesDiff: DiffNode<String>,
  val activitiesDiff: DiffNode<String>,
  val receiversDiff: DiffNode<String>,
  val providersDiff: DiffNode<String>,
  val permissionsDiff: DiffNode<String>,
  val metadataDiff: DiffNode<String>,
  val packageSizeDiff: DiffNode<Long>,
  val dexInfoDiff: DiffNode<String> = DiffNode(""),
  val resourcesSizeDiff: DiffNode<Long> = DiffNode(0L),
  val resourceInfoDiff: DiffNode<String> = DiffNode(""),
  var added: Int = 0,
  var removed: Int = 0,
  var changed: Int = 0,
  var moved: Int = 0,
  var newInstalled: Boolean = false,
  var deleted: Boolean = false,
  var isTrackItem: Boolean = false,
  val archivedDiff: DiffNode<Boolean> = DiffNode(false),
  // A missing new value alone is ambiguous for legacy, added and removed rows.
  var activitiesIncomplete: Boolean = false,
  var otherDetailsIncomplete: Boolean = false
) : Serializable {
  // Only the list that produced this row may retry a partial database read.
  // Process-local revisions are never part of a cache or navigation payload.
  @Transient
  internal var detailSource: DetailSource? = null

  internal class DetailSource(val previous: Long, val current: Long?, val revision: Long)

  @JsonClass(generateAdapter = true)
  data class DiffNode<T>(val old: T, val new: T? = null) : Serializable {
    private companion object {
      const val serialVersionUID = 1L
    }
  }

  val comparisonIncomplete: Boolean get() = activitiesIncomplete || otherDetailsIncomplete

  fun isNothingChanged() = !comparisonIncomplete && added == 0 && removed == 0 && changed == 0 && moved == 0 &&
    (archivedDiff.new == null || archivedDiff.new == archivedDiff.old)

  private companion object {
    const val serialVersionUID = 1L
  }
}

internal fun List<SnapshotDiffItem>.rememberDetailSource(previous: Long, current: Long?, revision: Long) {
  val source = SnapshotDiffItem.DetailSource(previous, current, revision)
  for (row in this) {
    if (!row.comparisonIncomplete || (row.newInstalled && current == null)) continue
    // A discarded field uses "", not "[]". Malformed nonblank payloads and
    // explicit unavailability flags won't improve with a fresh read budget.
    val fields = listOf(
      row.nativeLibsDiff, row.servicesDiff, row.activitiesDiff, row.receiversDiff,
      row.providersDiff, row.permissionsDiff, row.metadataDiff, row.dexInfoDiff, row.resourceInfoDiff
    )
    if (fields.any { it.new == "" || (it.old.isEmpty() && (it.new != null || row.newInstalled || row.deleted)) }) {
      row.detailSource = source
    }
  }
}
