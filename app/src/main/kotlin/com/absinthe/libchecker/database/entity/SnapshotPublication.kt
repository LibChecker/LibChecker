package com.absinthe.libchecker.database.entity

import androidx.room3.Entity
import androidx.room3.PrimaryKey

/** A committed selection awaiting durable acknowledgement in the existing preferences. */
@Entity(tableName = "snapshot_publication")
data class SnapshotPublication(
  val token: String,
  val timestamp: Long,
  @PrimaryKey val slot: Int = 0
)
