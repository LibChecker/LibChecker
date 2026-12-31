"""Select or run deterministic instrumentation suites and verify their JUnit reports."""

import argparse
import base64
import json
import os
import re
import subprocess
import xml.etree.ElementTree as ET
from pathlib import Path

import android_test_profiles as profiles


ROOT = Path(__file__).resolve().parents[2]
COMMON = (
    "ui.preference.view.PreferenceSwitchInstrumentedTest",
    "domain.settings.ui.CloudRulesDialogInstrumentedTest#rulesRowShowsUpdateUntilTheNewCatalogIsActive",
    "domain.snapshot.track.ui.TrackActivityInstrumentedTest#retainedSearchReflectsReplacementTrackedPackages",
    "domain.app.list.ui.AppItemMeasureParityTest",
    "services.BadgeRendererInstrumentedTest",
    "services.BadgeExpansionInstrumentedTest",
    "data.app.LocalPackageChangeObserverInstrumentedTest",
    "domain.settings.ui.FloatingNavigationPreferenceInstrumentedTest#componentMonitorEntryAndServiceRequireAndroid10",
    "domain.app.list.ui.AppListReplacementLightInstrumentedTest",
    "domain.snapshot.backup.ui.SnapshotRestoreConfirmationInstrumentedTest",
    "domain.snapshot.backup.ui.SnapshotBackupLifecycleInstrumentedTest",
    "domain.app.list.presentation.AppListPreparationInstrumentedTest",
    "domain.app.detail.ui.ArchiveHeaderIdentityInstrumentedTest#twoVersionsOfTheSameAppUseTheirOwnLabelAndIcon",
    "database.HistoricalSnapshotComparisonInstrumentedTest#oversizedCandidateAndUnchangedSiblingPreserveHealthyDetails",
    "database.HistoricalSnapshotComparisonInstrumentedTest#partialChunkFailureIsLocalToOneFieldAndExactQueriesSkipOtherPackages",
    "database.HistoricalSnapshotComparisonInstrumentedTest#readableWideNonCandidateIsNeverLoaded",
    "database.HistoricalSnapshotComparisonInstrumentedTest#wideRowsShareOneComparisonBudgetAndRetryOnlyOnTheOriginalRevision",
    "database.HistoricalSnapshotComparisonInstrumentedTest#oversizedRecoveredDetailStillOpensTheOriginalPartialRow",
    "database.HistoricalSnapshotComparisonInstrumentedTest#timeNodeWideChunksAndBothSidesCannotStraddleAReplacement",
    "utils.apk.AppFunctionReaderInstrumentedTest#declarationsFromReadableMembersSurviveMissingBase",
    "domain.snapshot.detail.ui.view.SnapshotDetailHorizontalAlignmentInstrumentedTest",
    "view.drawable.G2ComponentRenderingInstrumentedTest#chipsAndSegmentedControlsDrawAtCompactAndExpandedWidths",
    "utils.elf.NativeArchiveRegressionTest",
    "utils.manifest.ResourceParserInstrumentedTest",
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
    "utils.extensions.FragmentArgumentsInstrumentedTest",
    "domain.statistics.reference.ui.LibReferenceActionBarIconInstrumentedTest",
    "domain.statistics.reference.ui.LibReferenceAppsInstrumentedTest",
    "utils.extensions.PackageFeaturesTest",
    "data.statistics.PackageEvidenceInstrumentedTest#scansTwentyDexEntriesWithOneOpenAndStopsAtFirstCompleteMatch",
    "data.statistics.PackageEvidenceInstrumentedTest#oversizedAndCorruptEntriesKeepLaterHitsAndRetryUnknownResults",
    "data.statistics.PackageEvidenceInstrumentedTest#invalidDexStringsKeepEarlierAndLaterHitsAndRetryUnknownResults",
    "data.statistics.PackageEvidenceInstrumentedTest#cancellationReleasesTheBorrowedArchiveAndSharedDexBudget",
    "utils.timber.FileLoggingTreeInstrumentedTest#stalledWriterKeepsMainThreadDiskFreeAndPreservesUrgentLogs",
    "utils.timber.FileLoggingTreeInstrumentedTest#rotationKeepsTwoPreviousLogsAndRecreatesEvictedCurrentFile",
    "utils.timber.FileLoggingTreeInstrumentedTest#unavailableStorageAndStalledWriterNeverReturnAnOldLog",
    "utils.timber.FileLoggingTreeInstrumentedTest#settingsSharesThePlantedTreeAfterFlushingTheLatestMessage",
    "domain.app.list.export.LcAppsExportInstrumentedTest",
    "domain.snapshot.list.capture.CaptureSnapshotBatchInstrumentedTest",
    "services.ShootServiceFailureInstrumentedTest",
    "domain.snapshot.detail.ui.SnapshotRoundTripJourneyTest",
    "domain.snapshot.detail.ui.SnapshotDetailNavigationInstrumentedTest#newInstallPopupShowsBothInstallationAndIncompleteActivities",
    "domain.snapshot.detail.ui.SnapshotDetailNavigationInstrumentedTest#incompleteActivitiesReplaceTheEmptyMessageAndLeaveKnownServiceChangesVisible",
    "domain.snapshot.detail.ui.SnapshotDetailNavigationInstrumentedTest#libraryDetailsRestoreLanguageWithoutCreatingAppOrInsightSessions",
    "domain.snapshot.comparison.usecase.CompareSnapshotCacheFailureInstrumentedTest",
    "domain.snapshot.comparison.usecase.InstalledSnapshotEquivalenceInstrumentedTest",
    "domain.statistics.reference.usecase.NativeLibScanReuseInstrumentedTest#installedSnapshotDirectoriesMatchFullZipReads",
    "domain.snapshot.timenode.ui.view.SnapshotContributionWallInstrumentedTest#tilesFadeFromPlaceholderAcrossWeeksWithoutRestartingOnSelection",
    "domain.snapshot.list.presentation.SnapshotComparisonBaselineInstrumentedTest",
    "domain.app.detail.ui.DetailInstallationInstrumentedTest#replacementDismissesOldAnalysisSheet",
    "domain.app.detail.ui.DetailInstallationInstrumentedTest#replacementDismissesTheOutgoingTabsElfSheet",
    "domain.app.detail.ui.DetailInstallationInstrumentedTest#replacementClosesFeatureVersionsAndIconsButNotOtherWindows",
    "domain.app.detail.ui.DetailInstallationInstrumentedTest#reinstalledPackageKeepsAvailableOnlineAction",
    "domain.app.detail.ui.AppDetailIntentInstrumentedTest#advancedMenuKeepsAllOptionsAcrossTabsAndCollapsedTitleOpensActions",
    "domain.app.detail.ui.AppDetailIntentInstrumentedTest#openMenuRefreshesSharedPreferencesAfterResume",
    "domain.app.detail.ui.AppDetailIntentInstrumentedTest#expandedTitleStaysHiddenAfterLeavingBundleMember",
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
    "database.SnapshotRepositoryInstrumentedTest#archiveDeduplicationKeepsLocalRowsAcrossTimestampBatches",
    "database.SnapshotRepositoryInstrumentedTest#archivePagesPreserveDuplicateNamesAndWideIdsAcrossBoundaries",
    "database.SnapshotRepositoryInstrumentedTest#largeArchiveRepresentativeBackfill",
    "database.SnapshotRepositoryInstrumentedTest#contributionWallReadsOnlyUpdatesInsideEachSnapshotInterval",
    "database.SnapshotRepositoryInstrumentedTest#historyPageUsesTimestampIndexAndStaysConsistentDuringReplacement",
    "database.SnapshotIndexMigrationInstrumentedTest",
    "data.statistics.ChartManifestReadInstrumentedTest",
    "data.statistics.CachedAndroidDistributionRepositoryInstrumentedTest",
    "data.app.insight.RulesDocumentFallbackTest",
    "domain.app.detail.insight.LibraryInsightSessionInstrumentedTest",
    "domain.app.detail.ui.view.LibraryInsightVisibilityInstrumentedTest",
    "domain.app.detail.insight.LibraryInsightOpenMeasurementTest",
    "data.statistics.OfficialChartRefreshInstrumentedTest",
    "data.rules.InstalledRulesBundleTest",
    "data.SettingsRepositoriesInstrumentedTest",
    "data.DisplayPreferencesInstrumentedTest",
    "data.rules.RuleLanguageInstrumentedTest",
    "domain.app.detail.ui.AppDetailIntentInstrumentedTest#apkSignaturesOpenIndependentlyOfTheInstalledDetail",
    "domain.app.detail.ui.AppDetailIntentInstrumentedTest#apkSignatureCanReopenImmediatelyAfterDismissal",
    "domain.app.detail.ui.AppDetailIntentInstrumentedTest#ordinaryApkKeepsCompareWithInstalledApp",
    "domain.settings.ui.AppearanceSettingsNavigationInstrumentedTest#appearanceSurvivesRecreationAndReturnsToTheSameSettingsPosition",
    "domain.settings.ui.AppearanceSettingsNavigationInstrumentedTest#amoledRepositoryWriteRecreatesAndRetainsAppearancePage",
    "domain.settings.ui.AppearanceSettingsNavigationInstrumentedTest#concurrentWindowThemeRequestsRecreateBothActivities",
)


# Balance the two PR runners by measured suite time, not method count. Match
# whole packages so class selectors and their required methods always stay together.
DETAIL_PACKAGES = tuple("com.absinthe.libchecker." + package for package in (
    "domain.app.detail.", "domain.snapshot.detail.",
    "utils.extensions.",
))


def in_shard(name, shard, api):
    # API 29 detail also runs the restore journey. Move its database suites
    # together to the core runner to balance wall time without splitting classes.
    detail = name.startswith(DETAIL_PACKAGES) or (api != 29 and name.startswith("com.absinthe.libchecker.database."))
    return shard == "all" or shard == ("detail" if detail else "core")


def selectors(api, shard="all", profile="full"):
    suites = list(COMMON)
    if api < 30:
        suites.append("domain.app.detail.action.InstallSourceCompatibilityInstrumentedTest#legacyLookupExposesOnlyTheInstallerAndDistinguishesMissingTargets")
    if api >= 29:
        suites.append("data.monitor.MonitorBroadcastInstrumentedTest")
        suites.append("domain.app.detail.ui.AppDetailIntentInstrumentedTest#recreationResolvesStaleMemberAgainstItsParentAndFallsBackWhenMissing")
        suites.append("domain.app.packageinfo.PrepareApkAnalysisPackageInstrumentedTest")
    if api >= 31:
        suites.append("utils.extensions.ComposeResourcesApkSetTest")
        suites.append("domain.statistics.reference.usecase.NativeLibScanReuseInstrumentedTest#referenceAppsKeepCompanionValidatedLibraries")
        suites.append("domain.statistics.reference.usecase.NativeLibScanReuseInstrumentedTest#frozenReferencesRejectForeignSplitsAndRetryRepairedLibraries")
        suites.append("domain.statistics.reference.usecase.NativeLibScanReuseInstrumentedTest#missingActionIsRetriedAfterManifestRepairWithoutRescanning")
    if api >= 33:
        suites.append("domain.settings.ui.AppearanceSettingsNavigationInstrumentedTest#repositoryWritesUpdateVisibleControlsAndStoppedHomeWithoutRecreation")
    if api >= 36:
        suites.append("appfunctions.AppFunctionQueriesTest")
    if api >= 37:
        suites.append("ui.CoreScreenshotTest")
    names = ["com.absinthe.libchecker." + suite for suite in suites]
    return [name for name in profiles.select(names, profile) if in_shard(name, shard, api)]


def expected_cases(api, shard="all", profile="full", *, exact=False):
    required = set(selectors(api))
    # These suites already run in full. Require their regression cases in the report
    # without also scheduling individual methods in AndroidJUnitRunner.
    required.update((
        "com.absinthe.libchecker.domain.snapshot.backup.ui.SnapshotBackupLifecycleInstrumentedTest#recreatedScopeOpensSnapshotsOnlyOnceAndCancelledPickerResumesRestore",
        "com.absinthe.libchecker.domain.snapshot.backup.ui.SnapshotBackupLifecycleInstrumentedTest#cancellingRecreatedScopeResumesRestoreWithoutOpeningAPicker",
        "com.absinthe.libchecker.domain.snapshot.comparison.presentation.SnapshotComparisonViewModelInstrumentedTest#retriedComparisonCanRecoverDetailsFromTheWinningRevisionOnly",
        "com.absinthe.libchecker.domain.snapshot.list.presentation.SnapshotComparisonBaselineInstrumentedTest#unrelatedLiveInvalidationDoesNotBlockDetailRecoveryButTargetChangesDo",
        "com.absinthe.libchecker.domain.app.list.presentation.AppListPreparationInstrumentedTest#jumpingPastBlockedDeferredRowsPreparesVisibleAndAdjacentRows",
        "com.absinthe.libchecker.domain.app.list.presentation.AppListPreparationInstrumentedTest#aSupersededViewportCannotPublishAnOldInstallation",
        "com.absinthe.libchecker.domain.app.list.presentation.AppListPreparationInstrumentedTest#blockedNeighborDoesNotDuplicateOrDelayVisibleRows",
        "com.absinthe.libchecker.domain.snapshot.backup.ui.SnapshotBackupLifecycleInstrumentedTest#backupSizeComesFromTheLiveApplicationDatabase",
        "com.absinthe.libchecker.domain.snapshot.backup.ui.SnapshotBackupLifecycleInstrumentedTest#backupUsesStrictSizeBoundaryOnlyWhenHistoryExists",
        "com.absinthe.libchecker.domain.app.list.presentation.AppListPreparationInstrumentedTest#compileSdkReadsOnlyWhenShown",
        "com.absinthe.libchecker.domain.app.list.presentation.AppListPreparationInstrumentedTest#aThousandRowsPrepareOnlyTheFirstWindowAndCreateEachIconOnce",
        "com.absinthe.libchecker.domain.app.list.presentation.AppListPreparationInstrumentedTest#frameworkFilterUsesOneSnapshotAndOnlyQueriesMissingOrDifferentInstalls",
        "com.absinthe.libchecker.domain.snapshot.comparison.usecase.InstalledSnapshotEquivalenceInstrumentedTest#activityFailureAloneStaysVisibleAndNeverShowsNoChanges",
        "com.absinthe.libchecker.domain.snapshot.list.presentation.SnapshotComparisonBaselineInstrumentedTest#failedCaptureReportsOnceWithoutChangingSelection",
        "com.absinthe.libchecker.domain.snapshot.list.presentation.SnapshotComparisonBaselineInstrumentedTest#failedRefreshCannotOverwriteCaptureFailureWhileThePageIsAway",
        "com.absinthe.libchecker.services.ShootServiceFailureInstrumentedTest#overBudgetCapturePublishesAndAppliesRetention",
        "com.absinthe.libchecker.domain.statistics.reference.ui.LibReferenceAppsInstrumentedTest#liveMembershipSurvivesFeatureBatchesButNotReopeningTheSameReference",
        "com.absinthe.libchecker.domain.statistics.reference.ui.LibReferenceAppsInstrumentedTest#liveMembershipRetriesFailedReadsAndInvalidatesOnInstallationAndFilterChanges",
        "com.absinthe.libchecker.domain.statistics.reference.ui.LibReferenceAppsInstrumentedTest#changingInstallationOrSystemFilterWhileBuildingRowsDiscardsOldResults",
        "com.absinthe.libchecker.domain.statistics.reference.ui.LibReferenceAppsInstrumentedTest#liveMembershipWaitsForRoomToMatchTheInstalledVersion",
        "com.absinthe.libchecker.domain.statistics.reference.ui.LibReferenceAppsInstrumentedTest#liveScanDiscardsSupersededInstallationsButKeepsFeatureBatches",
        "com.absinthe.libchecker.domain.statistics.reference.ui.LibReferenceAppsInstrumentedTest#liveActionTargetsRequireTheMatchingInstallation",
    ))
    if api >= 31:
        required.add("com.absinthe.libchecker.utils.extensions.ComposeResourcesApkSetTest#archiveEntryMergesSplitComponentsByType")
        required.add("com.absinthe.libchecker.utils.extensions.ComposeResourcesApkSetTest#archiveHeaderUsesOnlyValidatedSplits")
        required.add("com.absinthe.libchecker.utils.extensions.ComposeResourcesApkSetTest#archiveComparisonUsesOnlyValidatedSplits")
        required.add("com.absinthe.libchecker.utils.extensions.ComposeResourcesApkSetTest#invalidArchiveMembersContributeNeitherComponentsNorNativeOrDexEvidence")
        required.add("com.absinthe.libchecker.utils.extensions.ComposeResourcesApkSetTest#elfDetailUsesTheSelectedMemberEvenWhenAnInstallationOrSiblingHasTheSameName")
        required.add("com.absinthe.libchecker.utils.extensions.ComposeResourcesApkSetTest#splitActionsRejectInvalidAndUnknownMembers")
        required.add("com.absinthe.libchecker.utils.extensions.ComposeResourcesApkSetTest#nativeTabsRetryIncompleteSelectedAbiAndKeepBaseLibraries")
        required.add("com.absinthe.libchecker.utils.extensions.ComposeResourcesApkSetTest#declaredSplitActionsAgreeAcrossDetailExportStatisticsAndReferences")
    if api >= 36:
        required.add("com.absinthe.libchecker.appfunctions.AppFunctionQueriesTest#oneSidedMalformedDataAndUnavailableStatsSurviveListAndExactReports")
        required.add("com.absinthe.libchecker.appfunctions.AppFunctionQueriesTest#unreadableHistoricalFieldsAreExcludedFromCountsAndExactDetails")
        required.add("com.absinthe.libchecker.appfunctions.AppFunctionQueriesTest#incompleteActivitiesAreReportedWithoutInventingChanges")
        required.add("com.absinthe.libchecker.appfunctions.AppFunctionQueriesTest#exactLiveComparisonScansOneCandidateAndDoesNotPruneUnrelatedCache")
        required.add("com.absinthe.libchecker.appfunctions.AppFunctionQueriesTest#exactHistoricalComparisonPreservesPairingAndMissingPackageSemantics")
    schemas = ROOT / "app/schemas/com.absinthe.libchecker.database.LCDatabase"
    for schema in schemas.glob("*.json"):
        required.add(
            "com.absinthe.libchecker.database.HistoricalMigrationInstrumentedTest"
            f"#preservesHistoryAcrossUpgradeAndReopen[schema {schema.stem}]"
        )
    if api >= 37:
        for method in ("homeRow", "detailHeader", "librarySheet", "referenceChart", "snapshotRow"):
            for variant in ("english-light", "chinese-dark-large"):
                required.add(f"com.absinthe.libchecker.ui.CoreScreenshotTest#{method}[{variant}]")
    required = {name for name in required if in_shard(name, shard, api)}
    if profile != "full":
        return profiles.required_cases(selectors(api, shard, profile), required)
    if exact:
        required.update(profiles.required_cases(selectors(api, shard), required))
    return required


def verify(directory, api, shard="all", profile="full", *, exact=False):
    expected = expected_cases(api, shard, profile, exact=exact)
    if not expected:
        raise SystemExit("Empty Android test selection")
    observed = set()
    failures = []
    count = 0
    for report in directory.rglob("TEST-*.xml"):
        for case in ET.parse(report).iter("testcase"):
            name = case.get("classname", "")
            method = case.get("name", "")
            if not in_shard(name, shard, api):
                failures.append(f"Unexpected class in {shard}: {name}")
            if (exact or profile != "full") and f"{name}#{method}" not in expected:
                failures.append(f"Unexpected case: {name}#{method}")
            if f"{name}#{method}" in observed:
                failures.append(f"Duplicate case: {name}#{method}")
            observed.update((name, f"{name}#{method}"))
            outcome = next(
                (tag for tag in ("failure", "error", "skipped") if case.find(tag) is not None),
                None,
            )
            if outcome:
                detail = case.find(outcome)
                message = detail.get("message", "") + "\n" + (detail.text or "")
                reason = message.strip().split("\n", 1)[0][:240]
                failures.append(f"{outcome}: {name}.{method} {reason}".rstrip())
                for filename, data in re.findall(r"SCREENSHOT ([a-z0-9-]+) ([A-Za-z0-9+/=]+)", message):
                    images = directory / "screenshots"
                    images.mkdir(exist_ok=True)
                    (images / f"{filename}.png").write_bytes(base64.b64decode(data, validate=True))
            else:
                count += 1
    failures.extend(f"Missing suite or case: {name}" for name in sorted(expected - observed))
    print(f"### Android core tests (API {api})\n\n{count} passed")
    if failures:
        print("\n".join(f"- {failure}" for failure in failures))
        raise SystemExit(1)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("api", type=int, choices=(29, 37))
    parser.add_argument("--shard", choices=("all", "core", "detail"), default="all")
    parser.add_argument("--profile", default="full", help="full or smoke[,domain,...]")
    parser.add_argument("--history", type=Path, help="Rolling CI history for this API and shard")
    parser.add_argument("--started", type=Path, help="Watchdog start marker for fresh CI reports")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("directory", nargs="?", type=Path, help="Verify JUnit reports under this directory")
    mode.add_argument("--run", nargs=argparse.REMAINDER, help="Run the managed suite; pass remaining arguments to Gradle")
    args = parser.parse_args(argv)
    if args.directory is not None:
        timeout = None
        if args.started:
            if not args.started.is_file():
                raise SystemExit("Missing watchdog start marker")
            epoch = args.started.stat().st_mtime_ns
            stall = args.started.with_suffix(".timeout")
            if stall.is_file() and stall.stat().st_mtime_ns >= epoch:
                timeout = json.loads(stall.read_text())
            reports = list(args.directory.rglob("TEST-*.xml"))
            if not timeout and (not reports or any(report.stat().st_mtime_ns < epoch for report in reports)):
                raise SystemExit(f"Missing or stale API {args.api} results")
        if args.history:
            from android_history import record

            run = f"{os.environ['GITHUB_RUN_ID']}-{os.environ['GITHUB_RUN_ATTEMPT']}"
            try:
                record(args.directory, args.history, run, timeout)
            except (OSError, ValueError, TypeError, KeyError, ET.ParseError):
                print("::warning::Android timing history unavailable; checking reports directly")
        if timeout:
            raise SystemExit(f"Watchdog timeout: {timeout['case']} ({timeout['state']})")
        return verify(args.directory, args.api, args.shard, args.profile, exact=args.started is not None)

    if args.run is None:
        names = selectors(args.api, args.shard, args.profile)
        if not names:
            parser.error("Empty Android test selection")
        print(",".join(names))
        return

    if args.shard != "all" or args.profile != "full":
        parser.error("--run requires the full local suite")
    return run_gradle([args.api], args.run)


def run_gradle(apis, options):
    wrapper = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
    command = [str(wrapper), "-Pandroid.testInstrumentationRunnerArguments.offline=true"]
    env = os.environ.copy()
    for api in apis:
        command.extend([f":app:coreApi{api}FossDebugAndroidTest", "--rerun"])
        argument = "class" if len(apis) == 1 else f"core{api}"
        key = f"android.testInstrumentationRunnerArguments.{argument}"
        classes = ",".join(selectors(api))
        if os.name == "nt":
            # Keep the full filters out of cmd.exe's 8191-character command line.
            env[f"ORG_GRADLE_PROJECT_{key}"] = classes
        else:
            # Some /bin/sh implementations drop environment names containing dots.
            command.append(f"-P{key}={classes}")
    return subprocess.run([*command, *options], cwd=ROOT, env=env).returncode


if __name__ == "__main__":
    raise SystemExit(main())
