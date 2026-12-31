import contextlib
import io
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import core_android_tests as core


class CoreAndroidLauncherTest(unittest.TestCase):
    def test_run_keeps_windows_arguments_short_and_preserves_the_filter_on_both_platforms(self):
        key = "ORG_GRADLE_PROJECT_android.testInstrumentationRunnerArguments.class"
        previous = os.environ.get(key)
        for platform in ("nt", "posix"):
            for api, options in ((29, []), (37, ["--dry-run"])):
                with self.subTest(api=api, platform=platform), patch("os.name", platform), patch("subprocess.run") as run:
                    run.return_value.returncode = 17
                    self.assertEqual(core.main([str(api), "--run", *options]), 17)
                    command = run.call_args.args[0]
                    wrapper = "gradlew.bat" if platform == "nt" else "gradlew"
                    self.assertEqual(command[0], str(core.ROOT / wrapper))
                    expected = ["-Pandroid.testInstrumentationRunnerArguments.offline=true", f":app:coreApi{api}FossDebugAndroidTest", "--rerun"]
                    if platform == "nt":
                        self.assertEqual(run.call_args.kwargs["env"][key].split(","), core.selectors(api))
                    else:
                        expected.append("-Pandroid.testInstrumentationRunnerArguments.class=" + ",".join(core.selectors(api)))
                    self.assertEqual(command[1:], [*expected, *options])
                    self.assertEqual(os.environ.get(key), previous)


class CoreAndroidReportsTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.report = self.root / "variant" / "TEST-emulator.xml"
        self.report.parent.mkdir()
        self.suite = ET.Element("testsuite")
        self.populate_report(37)

    def populate_report(self, api):
        self.suite.clear()
        for selector in sorted(core.expected_cases(api)):
            name, _, method = selector.partition("#")
            ET.SubElement(self.suite, "testcase", classname=name, name=method or "example")

    def verify(self, api=37):
        with contextlib.redirect_stdout(io.StringIO()):
            core.verify(self.root, api)

    def test_api_29_includes_archive_import_and_excludes_newer_suites(self):
        old = set(core.selectors(29))
        current = set(core.selectors(37))
        self.assertIn("com.absinthe.libchecker.data.app.LocalPackageChangeObserverInstrumentedTest", old & current)
        self.assertIn("com.absinthe.libchecker.data.monitor.MonitorBroadcastInstrumentedTest", old & current)
        self.assertIn("com.absinthe.libchecker.domain.app.packageinfo.PrepareApkAnalysisPackageInstrumentedTest", old)
        self.assertEqual(
            old - current,
            {"com.absinthe.libchecker.domain.app.detail.action.InstallSourceCompatibilityInstrumentedTest#legacyLookupExposesOnlyTheInstallerAndDistinguishesMissingTargets"},
        )
        self.assertEqual(
            {name.rsplit(".", 1)[-1] for name in current - old},
            {
                "ComposeResourcesApkSetTest",
                "NativeLibScanReuseInstrumentedTest#referenceAppsKeepCompanionValidatedLibraries",
                "NativeLibScanReuseInstrumentedTest#frozenReferencesRejectForeignSplitsAndRetryRepairedLibraries",
                "NativeLibScanReuseInstrumentedTest#missingActionIsRetriedAfterManifestRepairWithoutRescanning",
                "AppFunctionQueriesTest",
                "CoreScreenshotTest",
                "AppearanceSettingsNavigationInstrumentedTest#repositoryWritesUpdateVisibleControlsAndStoppedHomeWithoutRecreation",
            },
        )

    def test_pr_shards_partition_classes_and_required_cases_in_order(self):
        for api in (29, 37):
            full = core.selectors(api)
            groups = [core.selectors(api, shard) for shard in ("core", "detail")]
            self.assertCountEqual(groups[0] + groups[1], full)
            classes = [{name.partition("#")[0] for name in group} for group in groups]
            self.assertTrue(classes[0] and classes[1])
            self.assertTrue(classes[0].isdisjoint(classes[1]))
            for group, owners, shard in zip(groups, classes, ("core", "detail")):
                self.assertEqual(group, [name for name in full if name.partition("#")[0] in owners])
                expected = {name for name in core.expected_cases(api) if name.partition("#")[0] in owners}
                self.assertEqual(core.expected_cases(api, shard), expected)

    def test_shard_rejects_wrong_runner_and_duplicate_cases(self):
        cases = list(self.suite)
        self.suite.clear()
        self.suite.extend(case for case in cases if core.in_shard(case.get("classname"), "detail", 37))
        ET.ElementTree(self.suite).write(self.report)
        with contextlib.redirect_stdout(io.StringIO()):
            core.verify(self.root, 37, "detail")
            for extra in (self.suite[0], next(case for case in cases if core.in_shard(case.get("classname"), "core", 37))):
                self.suite.append(extra)
                ET.ElementTree(self.suite).write(self.report)
                with self.assertRaises(SystemExit):
                    core.verify(self.root, 37, "detail")
                self.suite.remove(extra)

    def test_complete_report(self):
        ET.ElementTree(self.suite).write(self.report)
        self.verify()

    def test_missing_parameter_fails_even_when_the_suite_ran(self):
        for method in ("homeRow[english-light]", "preservesHistoryAcrossUpgradeAndReopen[schema 12]"):
            case = next(case for case in self.suite if case.get("name") == method)
            self.suite.remove(case)
            ET.ElementTree(self.suite).write(self.report)
            with self.assertRaises(SystemExit):
                self.verify()
            self.suite.append(case)

    def test_minimum_report_only_satisfies_minimum_device(self):
        self.populate_report(29)
        ET.ElementTree(self.suite).write(self.report)
        self.verify(29)
        with self.assertRaises(SystemExit):
            self.verify()

    def test_install_source_cases_must_run_on_both_devices(self):
        cases = {
            "entryRequiresCurrentUserInstallationButNotAnEnabledApp",
            "sourceSheetSurvivesRecreationButClosesOnInPlaceReferenceReturn",
            "installSourceScrollsToDexoptWithFixedHeaderInShortWindows",
            "installSourceDefaultIconUsesSystemIconPlaceholder",
        }
        for api in (29, 37):
            self.populate_report(api)
            for method in cases:
                with self.subTest(api=api, method=method):
                    case = self.suite.find(f"testcase[@name='{method}']")
                    self.assertIsNotNone(case)
                    self.suite.remove(case)
                    ET.ElementTree(self.suite).write(self.report)
                    with self.assertRaises(SystemExit), contextlib.redirect_stdout(io.StringIO()) as output:
                        core.verify(self.root, api)
                    self.assertIn(method, output.getvalue())
                    self.suite.append(case)

    def test_required_regressions_run_once_and_cannot_disappear_from_a_passing_suite(self):
        common = {
            "replacementDismissesOldAnalysisSheet",
            "replacementDismissesTheOutgoingTabsElfSheet",
            "replacementClosesFeatureVersionsAndIconsButNotOtherWindows",
            "reinstalledPackageKeepsAvailableOnlineAction",
            "newInstallPopupShowsBothInstallationAndIncompleteActivities",
            "incompleteActivitiesReplaceTheEmptyMessageAndLeaveKnownServiceChangesVisible",
            "libraryDetailsRestoreLanguageWithoutCreatingAppOrInsightSessions",
            "activityFailureAloneStaysVisibleAndNeverShowsNoChanges",
            "failedCaptureReportsOnceWithoutChangingSelection",
            "failedRefreshCannotOverwriteCaptureFailureWhileThePageIsAway",
            "overBudgetCapturePublishesAndAppliesRetention",
            "archiveDeduplicationKeepsLocalRowsAcrossTimestampBatches",
            "backupSizeComesFromTheLiveApplicationDatabase",
            "backupUsesStrictSizeBoundaryOnlyWhenHistoryExists",
            "compileSdkReadsOnlyWhenShown",
            "aThousandRowsPrepareOnlyTheFirstWindowAndCreateEachIconOnce",
            "frameworkFilterUsesOneSnapshotAndOnlyQueriesMissingOrDifferentInstalls",
            "twoVersionsOfTheSameAppUseTheirOwnLabelAndIcon",
            "oversizedCandidateAndUnchangedSiblingPreserveHealthyDetails",
            "partialChunkFailureIsLocalToOneFieldAndExactQueriesSkipOtherPackages",
            "readableWideNonCandidateIsNeverLoaded",
            "wideRowsShareOneComparisonBudgetAndRetryOnlyOnTheOriginalRevision",
            "oversizedRecoveredDetailStillOpensTheOriginalPartialRow",
            "timeNodeWideChunksAndBothSidesCannotStraddleAReplacement",
            "declarationsFromReadableMembersSurviveMissingBase",
            "recreatedScopeOpensSnapshotsOnlyOnceAndCancelledPickerResumesRestore",
            "cancellingRecreatedScopeResumesRestoreWithoutOpeningAPicker",
            "retriedComparisonCanRecoverDetailsFromTheWinningRevisionOnly",
            "unrelatedLiveInvalidationDoesNotBlockDetailRecoveryButTargetChangesDo",
            "jumpingPastBlockedDeferredRowsPreparesVisibleAndAdjacentRows",
            "aSupersededViewportCannotPublishAnOldInstallation",
            "blockedNeighborDoesNotDuplicateOrDelayVisibleRows",
            "liveMembershipSurvivesFeatureBatchesButNotReopeningTheSameReference",
            "liveMembershipRetriesFailedReadsAndInvalidatesOnInstallationAndFilterChanges",
            "changingInstallationOrSystemFilterWhileBuildingRowsDiscardsOldResults",
            "liveMembershipWaitsForRoomToMatchTheInstalledVersion",
            "liveScanDiscardsSupersededInstallationsButKeepsFeatureBatches",
            "liveActionTargetsRequireTheMatchingInstallation",
            "scansTwentyDexEntriesWithOneOpenAndStopsAtFirstCompleteMatch",
            "oversizedAndCorruptEntriesKeepLaterHitsAndRetryUnknownResults",
            "invalidDexStringsKeepEarlierAndLaterHitsAndRetryUnknownResults",
            "cancellationReleasesTheBorrowedArchiveAndSharedDexBudget",
            "stalledWriterKeepsMainThreadDiskFreeAndPreservesUrgentLogs",
            "rotationKeepsTwoPreviousLogsAndRecreatesEvictedCurrentFile",
            "unavailableStorageAndStalledWriterNeverReturnAnOldLog",
            "settingsSharesThePlantedTreeAfterFlushingTheLatestMessage",
        }
        current_api_only = {
            "archiveEntryMergesSplitComponentsByType",
            "archiveHeaderUsesOnlyValidatedSplits",
            "archiveComparisonUsesOnlyValidatedSplits",
            "frozenReferencesRejectForeignSplitsAndRetryRepairedLibraries",
            "missingActionIsRetriedAfterManifestRepairWithoutRescanning",
            "invalidArchiveMembersContributeNeitherComponentsNorNativeOrDexEvidence",
            "elfDetailUsesTheSelectedMemberEvenWhenAnInstallationOrSiblingHasTheSameName",
            "splitActionsRejectInvalidAndUnknownMembers",
            "nativeTabsRetryIncompleteSelectedAbiAndKeepBaseLibraries",
            "oneSidedMalformedDataAndUnavailableStatsSurviveListAndExactReports",
            "unreadableHistoricalFieldsAreExcludedFromCountsAndExactDetails",
            "declaredSplitActionsAgreeAcrossDetailExportStatisticsAndReferences",
            "referenceAppsKeepCompanionValidatedLibraries",
            "incompleteActivitiesAreReportedWithoutInventingChanges",
            "exactLiveComparisonScansOneCandidateAndDoesNotPruneUnrelatedCache",
            "exactHistoricalComparisonPreservesPairingAndMissingPackageSemantics",
        }
        for api in (29, 37):
            self.populate_report(api)
            selectors = core.selectors(api)
            if api == 29:
                for method in current_api_only:
                    self.assertIsNone(self.suite.find(f"testcase[@name='{method}']"))
            for method in common | (current_api_only if api == 37 else set()):
                with self.subTest(api=api, method=method):
                    case = self.suite.find(f"testcase[@name='{method}']")
                    self.assertIsNotNone(case)
                    name = case.get("classname")
                    self.assertEqual(selectors.count(name) + selectors.count(f"{name}#{method}"), 1)
                    case.set("name", "otherPassingTest")
                    ET.ElementTree(self.suite).write(self.report)
                    with self.assertRaises(SystemExit), contextlib.redirect_stdout(io.StringIO()) as output:
                        core.verify(self.root, api)
                    self.assertIn(f"{name}#{method}", output.getvalue())
                    case.set("name", method)

    def test_missing_report_or_suite_fails(self):
        with self.assertRaises(SystemExit):
            self.verify()
        name = "com.absinthe.libchecker.appfunctions.AppFunctionQueriesTest"
        cases = self.suite.findall(f"testcase[@classname='{name}']")
        self.assertTrue(cases)
        for case in cases:
            self.suite.remove(case)
        ET.ElementTree(self.suite).write(self.report)
        with self.assertRaises(SystemExit), contextlib.redirect_stdout(io.StringIO()) as output:
            core.verify(self.root, 37)
        self.assertIn(f"- Missing suite or case: {name}", output.getvalue().splitlines())

    def test_screenshot_failure_exports_diagnostics_and_still_fails(self):
        failure = ET.SubElement(self.suite[0], "failure")
        failure.text = "SCREENSHOT home-diff cG5n\nSCREENSHOT ../outside cG5n"
        ET.ElementTree(self.suite).write(self.report)
        with self.assertRaises(SystemExit):
            self.verify()
        self.assertEqual((self.root / "screenshots/home-diff.png").read_bytes(), b"png")
        self.assertFalse((self.root / "outside.png").exists())

    def test_unsuccessful_case_fails_even_when_every_suite_has_a_pass(self):
        case = ET.SubElement(self.suite, "testcase", classname=core.selectors(37)[0], name="other")
        for outcome in ("skipped", "failure", "error"):
            with self.subTest(outcome=outcome):
                case[:] = [ET.Element(outcome)]
                ET.ElementTree(self.suite).write(self.report)
                with self.assertRaises(SystemExit):
                    self.verify()


class ProfileContractTest(unittest.TestCase):
    def methods(self, api, profile, shard="all"):
        return {s for s in core.expected_cases(api, shard, profile) if "#" in s}

    def test_every_profile_is_an_ordered_subset_and_union_preserves_full_coverage(self):
        combined = "smoke," + ",".join(sorted(core.profiles.DOMAINS))
        for api, counts in ((29, (241, 46)), (37, (233, 128))):
            full = core.selectors(api)
            self.assertEqual(core.selectors(api, profile=combined), full)
            for shard, count in zip(("core", "detail"), counts):
                self.assertEqual(len(self.methods(api, combined, shard)), count)
            for profile in ["smoke", combined, *("smoke," + d for d in core.profiles.DOMAINS)]:
                selected = core.selectors(api, profile=profile)
                self.assertEqual(len(selected), len(set(selected)))
                anchors = [s if s in full else s.partition("#")[0] for s in selected]
                self.assertEqual(anchors, sorted(anchors, key=full.index))
                self.assertFalse(any("#" in s and s.partition("#")[0] in selected for s in selected))
                a, b = (set(core.selectors(api, shard, profile)) for shard in ("core", "detail"))
                self.assertTrue(a.isdisjoint(b))
                self.assertEqual(a | b, set(selected))
                self.assertEqual(self.methods(api, profile), self.methods(api, profile, "core") |
                                 self.methods(api, profile, "detail"))
                self.assertTrue(self.methods(api, profile) <= self.methods(api, combined))
        with self.assertRaises(ValueError):
            core.selectors(37, profile="smoke,typo")

    def test_smoke_uses_only_supported_methods_and_domains_promote_whole_classes(self):
        smoke = self.methods(37, "smoke")
        self.assertEqual(len(smoke), 34)
        for name, count in (("LocalAppDataSourceInstrumentedTest", 5), ("PackageEvidenceInstrumentedTest", 4),
                            ("AppListPreparationInstrumentedTest", 6), ("NativeArchiveRegressionTest", 7),
                            ("LcAppsExportInstrumentedTest", 5), ("ComposeResourcesApkSetTest", 1),
                            ("InstalledRulesBundleTest", 1), ("AppDetailIntentInstrumentedTest", 1)):
            self.assertEqual(sum(f".{name}#" in s for s in smoke), count)
        self.assertFalse(any("ComposeResources" in s for s in self.methods(29, "smoke,archive")))
        self.assertEqual(sum(".ComposeResources" in s for s in self.methods(37, "smoke,archive")), 39)
        self.assertEqual(sum(".CoreScreenshotTest#" in s for s in self.methods(37, "smoke,screenshot")), 10)
        self.assertFalse(any(".CoreScreenshotTest#" in s for s in self.methods(29, "smoke,screenshot")))
        self.assertTrue(any("MonitorBroadcast" in s for s in self.methods(29, "smoke,monitor")))
        self.assertTrue(any("RoomBackup" in s for s in self.methods(37, "smoke,backup")))

    def test_partial_class_missing_duplicate_skipped_and_unplanned_methods_fail(self):
        with tempfile.TemporaryDirectory() as tmp, contextlib.redirect_stdout(io.StringIO()):
            root = Path(tmp)
            profile = "smoke,screenshot"
            suite = ET.Element("testsuite")
            for case in sorted(self.methods(37, profile)):
                owner, method = case.split("#")
                ET.SubElement(suite, "testcase", classname=owner, name=method)

            def verify():
                ET.ElementTree(suite).write(root / "TEST-device.xml")
                core.verify(root, 37, profile=profile)

            verify()
            for part in ("NativeArchiveRegressionTest", "CoreScreenshotTest"):
                case = next(c for c in suite if part in c.get("classname"))
                suite.remove(case)
                with self.assertRaises(SystemExit):
                    verify()
                suite.append(case)
            suite.append(case)
            with self.assertRaises(SystemExit):
                verify()
            suite.remove(case)
            ET.SubElement(case, "skipped")
            with self.assertRaises(SystemExit):
                verify()
            case[:] = []
            ET.SubElement(suite, "testcase", classname=case.get("classname"), name="unknown")
            with self.assertRaises(SystemExit):
                verify()
