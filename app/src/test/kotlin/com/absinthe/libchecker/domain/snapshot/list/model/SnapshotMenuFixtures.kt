package com.absinthe.libchecker.domain.snapshot.list.model

import com.absinthe.libchecker.domain.snapshot.display.SnapshotAbiDisplayData
import com.absinthe.libchecker.domain.snapshot.display.SnapshotAbiDisplayItem
import com.absinthe.libchecker.domain.snapshot.display.SnapshotItemAbiDisplayData
import com.absinthe.libchecker.domain.snapshot.display.SnapshotItemAppNameDisplayData
import com.absinthe.libchecker.domain.snapshot.display.SnapshotItemCardPresentation
import com.absinthe.libchecker.domain.snapshot.display.SnapshotItemDisplayData
import com.absinthe.libchecker.domain.snapshot.display.SnapshotItemStateIndicatorData

internal fun createSnapshotItemDisplayData(appName: String = "Example"): SnapshotItemDisplayData = SnapshotItemDisplayData(
  cardPresentation = SnapshotItemCardPresentation.Rounded,
  iconSource = null,
  packageName = "com.example",
  appName = SnapshotItemAppNameDisplayData(
    text = appName,
    showTrackIcon = false,
    packageStateLabel = null
  ),
  isNewInstalled = false,
  isDeleted = false,
  stateIndicator = SnapshotItemStateIndicatorData(
    added = 0,
    removed = 0,
    changed = 0,
    moved = 0,
    stateDescription = "",
    animate = true
  ),
  versionInfo = "1.0",
  packageSize = null,
  apiText = "Target: 37",
  abi = SnapshotItemAbiDisplayData(
    abiDisplayData = SnapshotAbiDisplayData(
      old = SnapshotAbiDisplayItem(
        text = "arm64-v8a",
        badgeRes = null,
        isMultiArch = false
      ),
      new = null
    ),
    showChangedAbi = false,
    tintChangedAbiBadge = false
  ),
  updateTimeDisplayData = null,
  highlightText = "",
  contentDescription = appName
)
