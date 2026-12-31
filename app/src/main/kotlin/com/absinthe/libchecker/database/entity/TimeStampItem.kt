package com.absinthe.libchecker.database.entity

import androidx.room3.Entity
import androidx.room3.PrimaryKey
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotTimeNode

@Entity(tableName = "timestamp_table")
data class TimeStampItem(
  @PrimaryKey override val timestamp: Long,
  override val topApps: String?,
  override val systemProps: String?
) : SnapshotTimeNode
