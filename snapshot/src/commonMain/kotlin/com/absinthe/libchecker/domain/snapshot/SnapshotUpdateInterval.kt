package com.absinthe.libchecker.domain.snapshot

data class SnapshotUpdateInterval(val timestamp: Long, val fromInclusive: Long, val toInclusive: Long)
