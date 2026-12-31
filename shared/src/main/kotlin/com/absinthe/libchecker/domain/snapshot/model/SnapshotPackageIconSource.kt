package com.absinthe.libchecker.domain.snapshot.model

sealed interface SnapshotPackageIconSource {
  interface InstalledPackage : SnapshotPackageIconSource {
    val packageName: String
  }

  data object Fallback : SnapshotPackageIconSource
}
