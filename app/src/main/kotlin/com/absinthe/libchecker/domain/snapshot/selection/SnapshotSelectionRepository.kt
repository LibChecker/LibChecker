package com.absinthe.libchecker.domain.snapshot.selection

import com.absinthe.libchecker.database.entity.SnapshotPublication

interface SnapshotSelectionRepository {
  var currentTimestamp: Long

  fun acknowledge(publication: SnapshotPublication): Boolean {
    currentTimestamp = publication.timestamp
    return true
  }
}
