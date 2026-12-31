package com.absinthe.libchecker.domain.app.model

// Only the latest delta is retained. A subscriber that misses a revision must rebuild its rows.
data class PackageDisplayChange(val revision: Long = 0, val packages: Set<String> = emptySet())
