package com.absinthe.libchecker.domain.snapshot.model

internal fun snapshotDiffItem(dexInfo: String = "[]"): SnapshotDiffItem = SnapshotDiffItem(
  packageName = "com.example",
  updateTime = 1,
  labelDiff = SnapshotDiffItem.DiffNode("Example", "Example"),
  versionNameDiff = SnapshotDiffItem.DiffNode("1", "1"),
  versionCodeDiff = SnapshotDiffItem.DiffNode(1, 1),
  abiDiff = SnapshotDiffItem.DiffNode(0, 0),
  targetApiDiff = SnapshotDiffItem.DiffNode(35, 35),
  compileSdkDiff = SnapshotDiffItem.DiffNode(35, 35),
  minSdkDiff = SnapshotDiffItem.DiffNode(24, 24),
  nativeLibsDiff = SnapshotDiffItem.DiffNode("[]", "[]"),
  servicesDiff = SnapshotDiffItem.DiffNode("[]", "[]"),
  activitiesDiff = SnapshotDiffItem.DiffNode("[]", "[]"),
  receiversDiff = SnapshotDiffItem.DiffNode("[]", "[]"),
  providersDiff = SnapshotDiffItem.DiffNode("[]", "[]"),
  permissionsDiff = SnapshotDiffItem.DiffNode("[]", "[]"),
  metadataDiff = SnapshotDiffItem.DiffNode("[]", "[]"),
  packageSizeDiff = SnapshotDiffItem.DiffNode(1, 1),
  dexInfoDiff = SnapshotDiffItem.DiffNode(dexInfo, dexInfo),
  resourcesSizeDiff = SnapshotDiffItem.DiffNode(1, 1),
  changed = 1
)
