"""Select deterministic instrumentation suites and verify their JUnit reports."""

import argparse
import base64
import re
import xml.etree.ElementTree as ET
from pathlib import Path


COMMON = (
    "domain.settings.ui.CloudRulesDialogInstrumentedTest#rulesRowShowsUpdateUntilTheNewCatalogIsActive",
    "domain.snapshot.track.ui.TrackActivityInstrumentedTest#retainedSearchReflectsReplacementTrackedPackages",
    "domain.app.list.ui.AppItemMeasureParityTest",
    "domain.app.list.ui.AppListReplacementLightInstrumentedTest",
    "domain.snapshot.backup.ui.SnapshotRestoreConfirmationInstrumentedTest",
    "domain.snapshot.backup.ui.SnapshotBackupLifecycleInstrumentedTest",
    "domain.snapshot.detail.ui.view.SnapshotDetailHorizontalAlignmentInstrumentedTest",
    "view.drawable.G2ComponentRenderingInstrumentedTest#chipsAndSegmentedControlsDrawAtCompactAndExpandedWidths",
    "utils.elf.NativeArchiveRegressionTest",
    "domain.home.HomeSearchJourneyTest",
    "domain.home.RecentVisitsInstrumentedTest#pressingACachedShortcutSurvivesARefreshUntilRelease",
    "domain.home.RecentVisitsInstrumentedTest#accessibleLongPressReloadsPinsChangedWhileThePopupWasClosed",
    "domain.app.sync.SyncAppListChangesInstrumentedTest",
    "data.app.LocalAppDataSourceInstrumentedTest#warmBatchReadsOnlyChangedPackagesAndPublishesTogether",
    "data.app.LocalAppDataSourceInstrumentedTest#overlappingRefreshesShareOneScanAndKeepWarmReadsAvailable",
    "data.app.LocalAppDataSourceInstrumentedTest#interruptingTheFirstReaderLetsTheWaitingReaderFinish",
    "data.app.LocalAppDataSourceInstrumentedTest#removalDuringEnumerationSurvivesRefreshAndLeavesOldSnapshotIntact",
    "data.app.LocalAppDataSourceInstrumentedTest#failedLookupAndFailedFallbackKeepUnknownRowsAndPublishConfirmedChanges",
    "domain.snapshot.comparison.presentation.SnapshotComparisonViewModelInstrumentedTest",
    "domain.statistics.reference.ui.LibReferenceAppsInstrumentedTest",
    "utils.extensions.PackageFeaturesTest",
    "domain.app.list.export.LcAppsExportInstrumentedTest",
    "domain.snapshot.list.capture.CaptureSnapshotBatchInstrumentedTest",
    "services.ShootServiceFailureInstrumentedTest",
    "domain.snapshot.detail.ui.SnapshotRoundTripJourneyTest",
    "domain.snapshot.comparison.usecase.CompareSnapshotCacheFailureInstrumentedTest",
    "domain.snapshot.comparison.usecase.InstalledSnapshotEquivalenceInstrumentedTest",
    "domain.statistics.reference.usecase.NativeLibScanReuseInstrumentedTest#installedSnapshotDirectoriesMatchFullZipReads",
    "domain.snapshot.timenode.ui.view.SnapshotContributionWallInstrumentedTest#tilesFadeFromPlaceholderAcrossWeeksWithoutRestartingOnSelection",
    "domain.snapshot.list.presentation.SnapshotComparisonBaselineInstrumentedTest",
    "domain.app.detail.ui.AppDetailIntentInstrumentedTest#backReturnsToTheAppThatOpenedReferences",
    "domain.app.detail.ui.AppDetailIntentInstrumentedTest#recreationPreservesNestedReferenceHistory",
    "domain.app.detail.ui.AppDetailIntentInstrumentedTest#recreationReattachesButExplicitReloadStartsANewAnalysis",
    "domain.app.detail.action.InstallSourceCompatibilityInstrumentedTest#entryRequiresCurrentUserInstallationButNotAnEnabledApp",
    "domain.app.detail.action.InstallSourceCompatibilityInstrumentedTest#sourceSheetSurvivesRecreationButClosesOnInPlaceReferenceReturn",
    "domain.app.detail.action.InstallSourceCompatibilityInstrumentedTest#distinguishesSystemImageFromInstalledDebugAppAndMissingTarget",
    "domain.app.detail.ui.view.SharedDetailViewsInstrumentedTest#installSectionsKeepCardBoundsCopyAndHiddenHeight",
    "domain.app.detail.ui.view.SharedDetailViewsInstrumentedTest#installSourceScrollsToDexoptWithFixedHeaderInShortWindows",
    "domain.app.detail.ui.view.SharedDetailViewsInstrumentedTest#installSourceDefaultIconUsesSystemIconPlaceholder",
    "domain.app.detail.presentation.AppPackageExportInstrumentedTest",
    "domain.app.detail.ui.AppDetailIntentInstrumentedTest#unrelatedDetailRequestClearsReferenceHistory",
    "database.HistoricalMigrationInstrumentedTest",
    "database.SnapshotRepositoryInstrumentedTest#wideDiffDoesNotEvictHealthyRowsAndOfflineRemovalsArePruned",
    "database.backup.RoomBackupInstrumentedTest",
    "database.SnapshotRepositoryInstrumentedTest#backupRestorePreservesComparisonAcrossBatchesAndRepeatedImports",
    "database.SnapshotRepositoryInstrumentedTest#archivePagesPreserveDuplicateNamesAndWideIdsAcrossBoundaries",
    "database.SnapshotRepositoryInstrumentedTest#largeArchiveRepresentativeBackfill",
    "database.SnapshotRepositoryInstrumentedTest#contributionWallReadsOnlyUpdatesInsideEachSnapshotInterval",
    "database.SnapshotRepositoryInstrumentedTest#historyPageUsesTimestampIndexAndStaysConsistentDuringReplacement",
    "database.SnapshotIndexMigrationInstrumentedTest",
    "data.statistics.ChartManifestReadInstrumentedTest",
    "data.statistics.CachedAndroidDistributionRepositoryInstrumentedTest",
    "data.app.insight.RulesDocumentFallbackTest",
    "domain.app.detail.insight.LibraryInsightSessionInstrumentedTest",
    "domain.app.detail.insight.LibraryInsightOpenMeasurementTest",
    "data.statistics.OfficialChartRefreshInstrumentedTest",
    "data.rules.InstalledRulesBundleTest",
    "data.SettingsRepositoriesInstrumentedTest",
    "data.DisplayPreferencesInstrumentedTest",
    "data.rules.RuleLanguageInstrumentedTest",
    "domain.app.detail.ui.AppDetailIntentInstrumentedTest#ordinaryApkKeepsCompareWithInstalledApp",
    "domain.settings.ui.AppearanceSettingsNavigationInstrumentedTest#appearanceSurvivesRecreationAndReturnsToTheSameSettingsPosition",
    "domain.settings.ui.AppearanceSettingsNavigationInstrumentedTest#amoledRepositoryWriteRecreatesAndRetainsAppearancePage",
    "domain.settings.ui.AppearanceSettingsNavigationInstrumentedTest#concurrentWindowThemeRequestsRecreateBothActivities",
)


def selectors(api):
    suites = list(COMMON)
    if api < 30:
        suites.append("domain.app.detail.action.InstallSourceCompatibilityInstrumentedTest#legacyLookupExposesOnlyTheInstallerAndDistinguishesMissingTargets")
    if api >= 29:
        suites.append("domain.app.detail.ui.AppDetailIntentInstrumentedTest#recreationResolvesStaleMemberAgainstItsParentAndFallsBackWhenMissing")
        suites.append("domain.app.packageinfo.PrepareApkAnalysisPackageInstrumentedTest")
    if api >= 31:
        suites.append("utils.extensions.ComposeResourcesApkSetTest")
    if api >= 33:
        suites.append("data.app.LocalPackageChangeObserverInstrumentedTest")
        suites.append("domain.settings.ui.AppearanceSettingsNavigationInstrumentedTest#repositoryWritesUpdateVisibleControlsAndStoppedHomeWithoutRecreation")
    if api >= 36:
        suites.append("appfunctions.AppFunctionQueriesTest")
    if api >= 37:
        suites.append("ui.CoreScreenshotTest")
    return ["com.absinthe.libchecker." + suite for suite in suites]


def expected_cases(api):
    required = set(selectors(api))
    schemas = Path(__file__).resolve().parents[2] / "app/schemas/com.absinthe.libchecker.database.LCDatabase"
    for schema in schemas.glob("*.json"):
        required.add(
            "com.absinthe.libchecker.database.HistoricalMigrationInstrumentedTest"
            f"#preservesHistoryAcrossUpgradeAndReopen[schema {schema.stem}]"
        )
    if api == 37:
        for method in ("homeRow", "detailHeader", "librarySheet", "referenceChart", "snapshotRow"):
            for variant in ("english-light", "chinese-dark-large"):
                required.add(f"com.absinthe.libchecker.ui.CoreScreenshotTest#{method}[{variant}]")
    return required


def verify(directory, api):
    passed = set()
    failures = []
    count = 0
    for report in directory.rglob("TEST-*.xml"):
        for case in ET.parse(report).iter("testcase"):
            name = case.get("classname", "")
            method = case.get("name", "")
            outcome = next(
                (tag for tag in ("failure", "error", "skipped") if case.find(tag) is not None),
                None,
            )
            if outcome:
                failures.append(f"{outcome}: {name}.{method}")
                detail = case.find(outcome)
                message = detail.get("message", "") + "\n" + (detail.text or "")
                for filename, data in re.findall(r"SCREENSHOT ([a-z0-9-]+) ([A-Za-z0-9+/=]+)", message):
                    images = directory / "screenshots"
                    images.mkdir(exist_ok=True)
                    (images / f"{filename}.png").write_bytes(base64.b64decode(data, validate=True))
            else:
                passed.add(name)
                passed.add(f"{name}#{method}")
                count += 1
    failures.extend(f"Missing suite or case: {name}" for name in sorted(expected_cases(api) - passed))
    print(f"### Android core tests (API {api})\n\n{count} passed")
    if failures:
        print("\n".join(f"- {failure}" for failure in failures))
        raise SystemExit(1)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("api", type=int, choices=(29, 37))
    parser.add_argument("directory", nargs="?", type=Path)
    args = parser.parse_args()
    if args.directory is None:
        print(",".join(selectors(args.api)))
    else:
        verify(args.directory, args.api)
