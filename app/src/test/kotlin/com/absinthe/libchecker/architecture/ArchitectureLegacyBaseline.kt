package com.absinthe.libchecker.architecture

/**
 * Boundary debt captured when ARCH-009, ARCH-010 and ARCH-011 were introduced.
 *
 * Remove entries as the corresponding dependency is fixed. productionBoundaries fails on both new
 * violations and stale entries, so this list cannot silently grow.
 */
internal val LEGACY_ARCHITECTURE_VIOLATIONS = setOf(
  "ARCH-002 com.absinthe.libchecker.RestartRestoreActivity -> com.absinthe.libchecker.database.backup.RoomBackup",
  "ARCH-009 com.absinthe.libchecker.domain.home.ui.MainActivity -> com.absinthe.libchecker.database.backup.RoomBackup",
  "ARCH-009 com.absinthe.libchecker.domain.snapshot.backup.presentation.SnapshotBackupViewModel -> com.absinthe.libchecker.database.backup.RoomBackup",
  "ARCH-009 com.absinthe.libchecker.domain.snapshot.backup.ui.SnapshotBackupBottomSheetDialogFragment -> com.absinthe.libchecker.database.backup.RoomBackup",
  "ARCH-009 com.absinthe.libchecker.domain.snapshot.backup.ui.SnapshotRoomBackupOwner -> com.absinthe.libchecker.database.backup.RoomBackup",
  "ARCH-010 com.absinthe.libchecker.data.app.update.AppUpdateInstallResultReceiver -> com.absinthe.libchecker.domain.home.ui.MainActivity",
  "ARCH-010 com.absinthe.libchecker.services.ShootService -> com.absinthe.libchecker.domain.home.ui.MainActivity",
  "ARCH-010 com.absinthe.libchecker.utils.extensions.ActivityExtensionsKt -> com.absinthe.libchecker.domain.app.detail.ui.AppDetailActivity",
  "ARCH-010 com.absinthe.libchecker.utils.extensions.ActivityExtensionsKt -> com.absinthe.libchecker.domain.app.detail.ui.dialog.OverlayDetailBottomSheetDialogFragment",
  "ARCH-010 com.absinthe.libchecker.utils.extensions.ActivityExtensionsKt -> com.absinthe.libchecker.domain.statistics.reference.ui.LibReferenceActivity",
  "ARCH-011 com.absinthe.libchecker.domain.about.ui.AboutFragment -> com.absinthe.libchecker.domain.settings.ui.SettingsListAppBarKt",
  "ARCH-011 com.absinthe.libchecker.domain.app.detail.ui.controller.DetailPackageComparisonController -> com.absinthe.libchecker.domain.snapshot.detail.ui.SnapshotDetailNavigationKt",
  "ARCH-011 com.absinthe.libchecker.domain.app.detail.ui.dialog.AppStatisticRuleDetailsDialog -> com.absinthe.libchecker.domain.statistics.chart.ui.StatisticPresentationKt",
  "ARCH-011 com.absinthe.libchecker.domain.app.detail.ui.view.AppStatisticAnalysisItemView -> com.absinthe.libchecker.domain.statistics.chart.ui.StatisticPresentationKt",
  "ARCH-011 com.absinthe.libchecker.domain.app.list.ui.AppListFragment -> com.absinthe.libchecker.domain.home.ui.AppListHost",
  "ARCH-011 com.absinthe.libchecker.domain.app.list.ui.AppListFragment -> com.absinthe.libchecker.domain.home.ui.view.RecentVisitDragKt",
  "ARCH-011 com.absinthe.libchecker.domain.app.list.ui.AppListFragment -> com.absinthe.libchecker.domain.home.ui.view.RecentVisitItem",
  "ARCH-011 com.absinthe.libchecker.domain.home.ui.HomePagerController -> com.absinthe.libchecker.domain.app.list.ui.AppListFragment",
  "ARCH-011 com.absinthe.libchecker.domain.home.ui.HomePagerController -> com.absinthe.libchecker.domain.settings.ui.SettingsContainerFragment",
  "ARCH-011 com.absinthe.libchecker.domain.home.ui.HomePagerController -> com.absinthe.libchecker.domain.snapshot.list.ui.SnapshotFragment",
  "ARCH-011 com.absinthe.libchecker.domain.home.ui.HomePagerController -> com.absinthe.libchecker.domain.statistics.reference.ui.LibReferenceFragment",
  "ARCH-011 com.absinthe.libchecker.domain.home.ui.MainActivity -> com.absinthe.libchecker.domain.app.detail.ui.AppDetailActivity",
  "ARCH-011 com.absinthe.libchecker.domain.home.ui.MainActivity -> com.absinthe.libchecker.domain.snapshot.backup.ui.SnapshotBackupBottomSheetDialogFragment",
  "ARCH-011 com.absinthe.libchecker.domain.home.ui.MainActivity -> com.absinthe.libchecker.domain.snapshot.backup.ui.SnapshotRoomBackupOwner",
  "ARCH-011 com.absinthe.libchecker.domain.settings.ui.InAppUpdateDialogView -> com.absinthe.libchecker.domain.snapshot.list.ui.view.SnapshotItemView",
  "ARCH-011 com.absinthe.libchecker.domain.settings.ui.SettingsContainerFragment -> com.absinthe.libchecker.domain.about.ui.AboutFragment",
  "ARCH-011 com.absinthe.libchecker.domain.snapshot.detail.ui.SnapshotDetailActivityKt -> com.absinthe.libchecker.domain.app.detail.ui.dialog.LibDetailDialogFragment",
  "ARCH-011 com.absinthe.libchecker.domain.snapshot.list.ui.SnapshotFragment -> com.absinthe.libchecker.domain.home.ui.INavViewContainer",
  "ARCH-011 com.absinthe.libchecker.domain.statistics.chart.ui.ClassifyDialogView -> com.absinthe.libchecker.domain.app.list.ui.adapter.AppAdapter",
  "ARCH-011 com.absinthe.libchecker.domain.statistics.reference.ui.LibReferenceActivity -> com.absinthe.libchecker.domain.app.list.ui.adapter.AppAdapter",
  "ARCH-011 com.absinthe.libchecker.domain.statistics.reference.ui.LibReferenceFragment -> com.absinthe.libchecker.domain.app.detail.ui.dialog.LibDetailDialogFragment",
  "ARCH-011 com.absinthe.libchecker.domain.statistics.reference.ui.LibReferenceFragment -> com.absinthe.libchecker.domain.app.list.ui.AdvancedMenuBSDFragment",
  "ARCH-011 com.absinthe.libchecker.domain.statistics.reference.ui.LibReferenceFragment -> com.absinthe.libchecker.domain.home.ui.INavViewContainer",
  "ARCH-011 com.absinthe.libchecker.domain.statistics.reference.ui.LibReferenceFragment -> com.absinthe.libchecker.domain.home.ui.StatisticsHost",
  "ARCH-011 com.absinthe.libchecker.domain.statistics.reference.ui.LibReferenceFragment -> com.absinthe.libchecker.domain.home.ui.view.RecentVisitDragKt",
  "ARCH-011 com.absinthe.libchecker.domain.statistics.reference.ui.LibReferenceFragment -> com.absinthe.libchecker.domain.home.ui.view.RecentVisitItem",
  "ARCH-011 com.absinthe.libchecker.domain.statistics.reference.ui.ReferenceTreemapDelegate -> com.absinthe.libchecker.domain.home.ui.StatisticsHost"
)
