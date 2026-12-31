package com.absinthe.libchecker.architecture

/**
 * Legacy dependencies predating their respective architecture checks.
 *
 * Remove entries as the corresponding dependency is fixed. productionBoundaries fails on both new
 * violations and stale entries, so this list cannot silently grow.
 */
internal val LEGACY_ARCHITECTURE_VIOLATIONS = setOf(
  "ARCH-017 com.absinthe.libchecker.domain.app.list.presentation.AppListUiState -> com.absinthe.libchecker.database.entity.LCItem",
  "ARCH-017 com.absinthe.libchecker.domain.snapshot.list.presentation.SnapshotUiState -> android.content.res.Resources",
  "ARCH-017 com.absinthe.libchecker.domain.snapshot.list.presentation.SnapshotUiState -> com.absinthe.libchecker.services.CaptureState",
  "ARCH-017 com.absinthe.libchecker.domain.statistics.reference.presentation.NativeLibraryCompanionsViewModel -> com.absinthe.libchecker.database.entity.LCItem",
  "ARCH-011 com.absinthe.libchecker.domain.app.detail.ui.controller.DetailPackageComparisonController -> com.absinthe.libchecker.domain.snapshot.detail.ui.SnapshotDetailNavigationKt",
  "ARCH-011 com.absinthe.libchecker.domain.home.ui.HomePagerController -> com.absinthe.libchecker.domain.app.list.ui.AppListFragment",
  "ARCH-011 com.absinthe.libchecker.domain.home.ui.HomePagerController -> com.absinthe.libchecker.domain.settings.ui.SettingsContainerFragment",
  "ARCH-011 com.absinthe.libchecker.domain.home.ui.HomePagerController -> com.absinthe.libchecker.domain.snapshot.list.ui.SnapshotFragment",
  "ARCH-011 com.absinthe.libchecker.domain.home.ui.HomePagerController -> com.absinthe.libchecker.domain.statistics.reference.ui.LibReferenceFragment",
  "ARCH-011 com.absinthe.libchecker.domain.home.ui.MainActivity -> com.absinthe.libchecker.domain.app.detail.ui.AppDetailActivity",
  "ARCH-011 com.absinthe.libchecker.domain.home.ui.MainActivity -> com.absinthe.libchecker.domain.snapshot.backup.ui.SnapshotBackupBottomSheetDialogFragment",
  "ARCH-011 com.absinthe.libchecker.domain.settings.ui.SettingsContainerFragment -> com.absinthe.libchecker.domain.about.ui.AboutFragment",
  "ARCH-011 com.absinthe.libchecker.domain.statistics.reference.ui.LibReferenceFragment -> com.absinthe.libchecker.domain.app.list.ui.AdvancedMenuBSDFragment"
)
