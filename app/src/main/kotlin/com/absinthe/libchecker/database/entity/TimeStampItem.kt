package com.absinthe.libchecker.database.entity

import androidx.room3.Entity
import androidx.room3.PrimaryKey

@Entity(tableName = "timestamp_table")
data class TimeStampItem(
  @PrimaryKey val timestamp: Long,
  val topApps: String?,
  val systemProps: String?
)
