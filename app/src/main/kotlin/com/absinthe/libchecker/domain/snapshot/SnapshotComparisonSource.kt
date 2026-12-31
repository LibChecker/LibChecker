package com.absinthe.libchecker.domain.snapshot

import com.absinthe.libchecker.domain.snapshot.model.SnapshotRecord
import com.absinthe.libchecker.domain.snapshot.model.SnapshotTimestampCount
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotTimeNode
import kotlinx.coroutines.flow.Flow

/** Read-only history used by the comparison picker, dashboard and mixed APK comparison. */
interface SnapshotComparisonSource {
  fun observeTarget(requested: Long): Flow<SnapshotTimestampCount?>
  fun observeTimeStamps(): Flow<List<SnapshotTimeNode>>
  suspend fun getSnapshot(timestamp: Long, packageName: String): SnapshotRecord?
}
