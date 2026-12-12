package com.absinthe.libchecker.domain.snapshot.detail.repository

import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import java.io.IOException

internal class SnapshotDetailTooLargeException : IOException("Snapshot detail payload exceeds cache budget")

interface SnapshotDetailPayloadRepository {
  suspend fun save(item: SnapshotDiffItem): String
  suspend fun load(id: String): SnapshotDiffItem?
}
