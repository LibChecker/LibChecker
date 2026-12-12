import contextlib
import io
from pathlib import Path
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import core_android_tests as core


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
        self.assertIn("com.absinthe.libchecker.domain.app.packageinfo.PrepareApkAnalysisPackageInstrumentedTest", old)
        self.assertEqual(
            old - current,
            {"com.absinthe.libchecker.domain.app.detail.action.InstallSourceCompatibilityInstrumentedTest#legacyLookupExposesOnlyTheInstallerAndDistinguishesMissingTargets"},
        )
        self.assertEqual(
            {name.rsplit(".", 1)[-1] for name in current - old},
            {
                "ComposeResourcesApkSetTest",
                "LocalPackageChangeObserverInstrumentedTest",
                "AppFunctionQueriesTest",
                "CoreScreenshotTest",
                "AppearanceSettingsNavigationInstrumentedTest#repositoryWritesUpdateVisibleControlsAndStoppedHomeWithoutRecreation",
            },
        )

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

    def test_missing_report_or_suite_fails(self):
        with self.assertRaises(SystemExit):
            self.verify()
        self.suite.remove(self.suite[0])
        ET.ElementTree(self.suite).write(self.report)
        with self.assertRaises(SystemExit):
            self.verify()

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
