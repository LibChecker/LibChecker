import contextlib
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import android_history as history
import core_android_tests as core
import database_restore as restore
import device_checks as phone


class RestorePhasesTest(unittest.TestCase):
    @unittest.skipIf(os.name == "nt", "The CI heap preflight uses Bash on Linux")
    def test_only_confirmed_heap_fallback_rebuilds_the_snapshot_once(self):
        script = Path(__file__).resolve().parents[1] / "check_api29_heap.sh"
        for codes, expected in (("0", 0), ("1", 1), ("16 0", 0), ("16 16", 16), ("16 1", 1)):
            with self.subTest(codes=codes), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                boot = root / "dev29_fixture.avd/snapshots/default_boot"
                boot.mkdir(parents=True)
                probe = root / ".github/scripts/database_restore.py"
                probe.parent.mkdir(parents=True)
                probe.write_text(
                    "import os, sys, pathlib\n"
                    "assert sys.argv[1:] == ['--check-api29-heap']\n"
                    "assert os.environ['ANDROID_AVD_HOME'] == os.getcwd()\n"
                    "codes = pathlib.Path('codes')\n"
                    "first, *rest = codes.read_text().split()\n"
                    "codes.write_text(' '.join(rest))\n"
                    "sys.exit(int(first))\n"
                )
                (root / "codes").write_text(codes)
                wrapper = root / "gradlew"
                wrapper.write_text('#!/bin/bash\necho "$*" >> tasks\n')
                wrapper.chmod(0o700)
                env = dict(os.environ, AVD_HOME=tmp, RUNNER_TEMP=tmp, ANDROID_HOME=tmp, GPU_MODE="test")
                result = subprocess.run(["bash", script], cwd=root, env=env)
                self.assertEqual(result.returncode, expected)
                self.assertEqual((root / "codes").read_text(), "")
                self.assertEqual(boot.exists(), not codes.startswith("16"))
                tasks = root / "tasks"
                if codes.startswith("16"):
                    self.assertEqual(tasks.read_text().splitlines(), [
                        "--non-interactive :app:coreApi29Setup -Pandroid.testoptions.manageddevices.emulator.gpu=test"
                    ])
                else:
                    self.assertFalse(tasks.exists())

    def test_order_and_version_gates(self):
        for api in (29, 37):
            calls = []
            with contextlib.redirect_stdout(io.StringIO()) as log:
                restore.run_journey("emulator-5580", api, lambda *a, **kw: calls.append((a, kw)))
            self.assertEqual(len(calls), 4 if api == 29 else 7)
            self.assertEqual(calls[0][1]["timeout"], 540)
            self.assertIn("permissionMenuOpensScannedReference", calls[1][0][0])
            self.assertIn("restoreWithLiveObservers", calls[-2][0][0])
            self.assertEqual(calls[-2][1]["timeout"], 180)
            self.assertIn("verifyPersistedDatabase", calls[-1][0][0])
            self.assertEqual("DONE rules-integration" in log.getvalue(), api == 37)
            if api == 37:
                self.assertEqual(calls[2][0][0], calls[4][0][0])
                self.assertIn("activateFixtureRules", calls[3][0])
                self.assertIn("expectedFlutterLabel", calls[4][0])

    def test_failure_is_attributed_and_stops_before_restore(self):
        def fail(selector, *args, **kwargs):
            if "activateFixtureRules" in args:
                raise RuntimeError("missing fixture")

        with patch.object(restore, "event") as event, contextlib.redirect_stdout(io.StringIO()) as log:
            with self.assertRaises(RuntimeError):
                restore.run_journey("emulator-5582", 37, fail)
        self.assertIn("FAILED rules-integration", log.getvalue())
        self.assertNotIn("START database-restore", log.getvalue())
        self.assertEqual(event.call_args.args[:2], ("rules-integration", "FIXTURE"))

    def test_success_requires_the_requested_method_and_clean_finish(self):
        status = ("INSTRUMENTATION_STATUS: class=com.absinthe.libchecker.A\n"
                  "INSTRUMENTATION_STATUS: test=verify\nINSTRUMENTATION_STATUS_CODE: 0\n")
        end = "OK (1 test)\nINSTRUMENTATION_CODE: -1\n"
        self.assertTrue(restore.completed(status + end, "A#verify"))
        for output in (status * 2 + end, status.replace("verify", "other") + end, status,
                       status + end.replace("-1", "0"), status.replace("CODE: 0", "CODE: -3") + end):
            self.assertFalse(restore.completed(output, "A#verify"))


class DeviceProfilesTest(unittest.TestCase):
    def test_preview_is_read_only_and_no_personal_restore(self):
        for profile in ("full", "smoke", "integration"):
            with patch.object(subprocess, "check_output", side_effect=["37", "", "4096"]) as read, \
                    patch.object(subprocess, "run") as write, contextlib.redirect_stdout(io.StringIO()) as output:
                phone.run("phone", profile, preview=True)
                write.assert_not_called()
                self.assertEqual(read.call_count, 3)
                self.assertNotIn("DatabaseRestoreJourney", output.getvalue())
                self.assertIn("HomeSearchJourney", output.getvalue())
                if profile == "full":
                    self.assertIn("CoreScreenshotTest", output.getvalue())
        with patch.object(subprocess, "check_output", side_effect=["29", "", "4096"]), \
                contextlib.redirect_stdout(io.StringIO()) as output:
            phone.run("phone", "smoke", preview=True)
        self.assertNotIn("ComposeResourcesApkSet", output.getvalue())

    def test_performance_is_baseline_only_unless_requested(self):
        with patch.object(subprocess, "run") as run:
            phone.performance("phone", "detail.gms", "warm")
            self.assertIn("baseline", run.call_args.args[0])
            self.assertNotIn("--allow-jetpack-media", run.call_args.args[0])
            phone.performance("phone", "list.scroll", "warm", measure=True)
            self.assertIn("run", run.call_args.args[0])
            self.assertNotIn("--allow-jetpack-media", run.call_args.args[0])
            with self.assertRaises(SystemExit):
                phone.performance("phone", "list.scroll", "")
        with patch.object(subprocess, "check_output", side_effect=["37", "1"]), self.assertRaises(SystemExit):
            phone.run("fake", "smoke")

    def test_reject_duplicate_and_unselected_cases_even_with_ok(self):
        case = "INSTRUMENTATION_STATUS: class=A\nINSTRUMENTATION_STATUS: test=first\nINSTRUMENTATION_STATUS_CODE: 0\n"
        with patch.object(phone, "expected_cases", return_value={"A#first"}):
            for count, extra in [(1, case), (2, case.replace("first", "second"))]:
                with self.assertRaises(SystemExit):
                    phone.verify_output(case + extra + f"OK ({count} tests)\nINSTRUMENTATION_CODE: -1", 37, "smoke")


class AttemptHistoryTest(unittest.TestCase):
    def test_evidence_precedes_synthetic_run_failure(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            marker = root / "started"
            marker.touch()
            (root / "TEST-x.xml").write_text(
                '<testsuite><testcase classname="A" name="test"><failure>Test failed with status -1</failure></testcase>'
                '<testcase classname="android-test" name="testRunFailed"><failure>Process crashed.</failure></testcase></testsuite>')
            log = root / "logcat-A-test.txt"
            log.write_text("name: RenderThread  >>> com.absinthe.libchecker.debug <<<\nsignal 6 (SIGABRT)\nEGL_BAD_CONTEXT")
            data = history.inspect_reports(root, marker, {"A#test", "A#later"})
            self.assertEqual(data, dict(categories=["RENDER_CRASH"], missing=1, skipped=0))
            log.write_text("name: RenderThread >>> unrelated.app <<<\nsignal 6 (SIGABRT)\nEGL_BAD_CONTEXT")
            self.assertEqual(history.inspect_reports(root, marker, {"A#test"})["categories"], ["APP_CRASH"])
            os.utime(log, (1, 1))
            os.utime(root / "TEST-x.xml", (1, 1))
            self.assertEqual(history.inspect_reports(root, marker, {"A#test"})["categories"], ["INCOMPLETE"])

    def test_evidence_required_for_specific_causes(self):
        for message, kind in (("java.lang.AssertionError: expected true", "ASSERTION"),
                              ("java.lang.AssertionError: target after 1000ms (resumed=[])", "UI_TIMEOUT"),
                              ("missing fixture", "FIXTURE"), ("adb: device offline", "DEVICE_OFFLINE"),
                              ("Test failed with status -1", "UNKNOWN"), ("EGL_BAD_CONTEXT", "UNKNOWN")):
            self.assertEqual(history.classify(message), kind)

    def test_attempts_are_not_retries_or_other_profiles(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp, "attempts.json")
            row = dict(run="1", attempt=1, context=[29, "full", "core"], revision="abc", passed=False,
                       seconds=3, missing=10, skipped=0, first_pass=False,
                       issues=[{"stage": "instrumentation", "category": "WATCHDOG"}])
            history.append_attempt(path, row)
            retry = dict(row, attempt=2, passed=True, seconds=1, missing=0, issues=[])
            history.append_attempt(path, retry)
            summary = history.append_attempt(path, retry)["matching"]
            self.assertEqual((summary["first_pass"], summary["first"], summary["attempts"]), (0, 1, 2))
            self.assertEqual((summary["p50"], summary["p95"]), (2, 3))
            self.assertEqual(summary["failures"], {"instrumentation:WATCHDOG": 1})
            other = dict(row, run="2", context=[29, "smoke", "core"])
            self.assertEqual(history.append_attempt(path, other)["matching"]["attempts"], 1)
            changed = history.append_attempt(path, dict(row, run="3", revision="def"))
            self.assertEqual((changed["matching"]["attempts"], changed["revision"]["attempts"]), (3, 1))
            self.assertEqual(len(json.loads(path.read_text())), 4)


    def test_preflight_recovery_is_not_a_first_pass_and_summary_has_no_payload(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            env = dict(API="29", SHARD="all", SUITE="restore", PROFILE="full", RUNNER_TEMP=tmp,
                       GITHUB_JOB="android-core", GITHUB_RUN_ID="91", GITHUB_RUN_ATTEMPT="1",
                       GITHUB_SHA="f" * 40, COMPLETION="success")
            with patch.dict(os.environ, env), contextlib.redirect_stdout(io.StringIO()):
                history.event("restore-boot", "EMULATOR_BOOT", 4.0)
                history.event("fresh-install", "PASS", 2.0)
                history.event("database-restore", "PASS", 3.0)
                history.ci_summary(root / "history.json")
            artifact = json.loads((root / "attempt-statistics.json").read_text())
            self.assertTrue(artifact["current"]["passed"])
            self.assertEqual(artifact["matching"]["first_pass"], 0)
            self.assertEqual(artifact["matching"]["p50"], 9.0)
            self.assertEqual(artifact["matching"]["failures"], {"restore-boot:EMULATOR_BOOT": 1})
            self.assertNotIn(tmp, str(artifact))

    def test_skips_and_missing_do_not_multiply_offline_failures(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            env = dict(API="29", SHARD="core", SUITE="core", PROFILE="full", RUNNER_TEMP=tmp,
                       GITHUB_JOB="android-core", GITHUB_RUN_ID="31", GITHUB_RUN_ATTEMPT="1",
                       GITHUB_SHA="e" * 40, COMPLETION="skipped")
            with patch.dict(os.environ, env), patch.object(core, "ROOT", root), \
                    patch.object(core, "expected_cases", return_value={"A#one", "A#two"}), \
                    contextlib.redirect_stdout(io.StringIO()):
                history.event("tests", "DEVICE_OFFLINE", 20, signal=True)
                history.event("instrumentation", "FAILED", 24)
                history.ci_summary(root / "history.json")
            artifact = json.loads((root / "attempt-statistics.json").read_text())
            self.assertEqual(artifact["matching"]["failures"], {"tests:DEVICE_OFFLINE": 1})
            self.assertEqual(artifact["matching"]["missing"], 2)
            self.assertEqual(artifact["matching"]["p95"], 24)
            self.assertFalse(artifact["current"]["passed"])
