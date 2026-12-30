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
import android_watchdog as watchdog
import core_android_tests as core
import database_restore as restore


def event(name, state="started"):
    return f"12-30 10:58:08.312  2850  3397 I TestRunner: {state}: {name}(com.absinthe.libchecker.Test)"


class WatchdogTest(unittest.TestCase):
    def setUp(self):
        self.log = io.StringIO()
        redirect = patch("sys.stdout", self.log)
        redirect.start()
        self.addCleanup(redirect.stop)
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.progress = watchdog.Progress(0)

    def test_heartbeats_and_replayed_events_do_not_extend_a_hang(self):
        progress = self.progress
        progress.gradle("Running tests on devices: coreApi37", 5)
        self.assertIsNone(progress.tick(40, "offline"))
        progress.events(["100.0  1  2 I LCWatchdog: tests=42", event("first")], 42)
        self.assertEqual(progress.total, "42")
        progress.events([event("first")], 71)
        self.assertIsNone(progress.tick(72, "device"))
        self.assertTrue(progress.warned)
        self.assertEqual(progress.tick(132, "device"), "diagnose")
        self.assertIsNone(progress.tick(160, "device"))
        self.assertEqual(progress.tick(222, "device"), "stop")
        progress.events([event("first", "finished"), event("second[schema 10]")], 223)
        self.assertFalse(progress.diagnosed)
        self.assertIsNone(progress.tick(224, "device"))
        self.assertTrue(progress.current.endswith("#second[schema 10]"))

    def test_logcat_replay_retains_duration_and_case_number(self):
        self.progress.events(["100.0 " + event("first"), "101.5 " + event("second"),
                              "103.5 " + event("first", "finished")], 1)
        self.assertIn("[1/?] finished com.absinthe.libchecker.Test#first (3.50s)", self.log.getvalue())
        self.assertTrue(self.progress.current.endswith("#second"))

    def test_cold_scan_has_distinct_bounded_budget(self):
        self.progress.events(["I TestRunner: started: searchOpensMatchingDetailAndBackRestoresResult"
                              "(com.absinthe.libchecker.domain.home.HomeSearchJourneyTest)"], 1)
        self.assertEqual(self.progress.tick(181, "device"), "diagnose")
        self.assertEqual(self.progress.tick(541, "device"), "stop")

    def test_stale_logs_partial_writes_and_late_flush(self):
        path = self.root / "logcat-Test-case.txt"
        path.write_text(event("old") + "\n" + event("old", "finished"))
        epoch = path.stat().st_mtime_ns + 1
        self.progress.reports(self.root, epoch, 1)
        self.assertFalse(self.progress.seen)
        path.write_text(event("previous"))
        self.progress.reports(self.root, 0, 2)
        self.progress.events([event("current")], 3)
        path.write_text(event("previous") + "\n" + event("previous", "finished") + "\n")
        self.progress.reports(self.root, 0, 4)
        self.assertTrue(self.progress.current.endswith("#current"))
        self.assertEqual(len(self.progress.indices), 2)
        self.progress.reports(self.root, 0, 5)
        self.assertEqual(self.progress.last, 3)

    def test_unfinished_utp_log_preserves_cold_scan_budget_without_adb(self):
        report = self.root / "TEST-coreApi37.xml"
        report.touch()
        os.utime(report, (1, 1))
        epoch = report.stat().st_mtime_ns + 1
        self.assertFalse(watchdog.fresh(report, epoch))
        path = self.root / "logcat-HomeSearchJourneyTest.txt"
        case = "searchOpensMatchingDetailAndBackRestoresResult(com.absinthe.libchecker.domain.home.HomeSearchJourneyTest)"
        path.write_text(f"I TestRunner: started: {case}\n")
        self.progress.reports(self.root, epoch, 1)
        self.assertIn(self.progress.current, watchdog.LIMITS)
        self.progress.reports(self.root, epoch, 182)
        self.assertEqual(self.progress.tick(182, "device"), "diagnose")
        with path.open("a") as stream:
            stream.write(f"I TestRunner: finished: {case}\n")
        self.progress.reports(self.root, epoch, 200)
        self.assertIsNone(self.progress.current)

    def test_only_explicit_boot_failure_without_test_evidence_can_retry(self):
        self.progress.gradle("Execution failed for task", 1)
        self.assertFalse(self.progress.can_retry(self.root, 0))
        self.progress.gradle("Failed to boot the emulator", 2)
        self.assertTrue(self.progress.can_retry(self.root, 0))
        (self.root / "TEST-coreApi29.xml").touch()
        self.assertFalse(self.progress.can_retry(self.root, 0))
        self.progress.events([event("first", "failed")], 3)
        self.assertFalse(self.progress.can_retry(self.root, 2**63))

    def test_confirmed_offline_retry_stops_at_instrumentation_boundary(self):
        self.progress.offline = True
        self.progress.gradle("adb: device offline", 1)
        self.assertTrue(self.progress.can_retry(self.root, 0))
        self.progress.gradle("Running tests on devices: coreApi29", 2)
        self.assertFalse(self.progress.can_retry(self.root, 0))

    def test_boot_recovery_runs_at_most_once(self):
        with patch.object(sys, "argv", ["watchdog", "37", "./gradlew"]), \
                patch.object(watchdog, "supervise", return_value=(1, True)) as attempt:
            self.assertEqual(watchdog.main(), 1)
            self.assertEqual(attempt.call_count, 2)

    def test_restore_retries_only_before_testing(self):
        with patch.object(restore, "run_copy", side_effect=[restore.BootFailure("boot"), 16]) as attempt:
            self.assertEqual(restore.verify_managed("29", heap_only=True), 16)
            self.assertEqual(attempt.call_count, 2)
        with patch.object(restore, "run_copy", side_effect=subprocess.TimeoutExpired("instrument", 120)) as attempt:
            with self.assertRaises(subprocess.TimeoutExpired):
                restore.verify_managed("37")
            attempt.assert_called_once()

    @unittest.skipUnless(os.name == "posix", "CI watchdog uses process groups")
    def test_gradle_exit_and_process_stop(self):
        with patch.object(watchdog, "ARTIFACTS", self.root), patch.object(watchdog, "REPORTS", self.root), \
                patch.object(watchdog, "emulators", return_value={}), patch("time.sleep", return_value=None):
            self.assertEqual(watchdog.supervise([sys.executable, "-c", "exit(9)"], 37, 1), (9, False))
            with patch.object(watchdog.Progress, "tick", return_value="stop"), patch.object(watchdog, "diagnose") as dump:
                result = watchdog.supervise([sys.executable, "-c", "import time; time.sleep(60)"], 37, 1)
                self.assertEqual(result, (124, False))
                dump.assert_called_once()
                self.assertIn("::error::Android watchdog deadline exceeded", self.log.getvalue())


class HistoryTest(unittest.TestCase):
    def test_reported_failure_is_not_also_missing(self):
        with tempfile.TemporaryDirectory() as tmp, contextlib.redirect_stdout(io.StringIO()) as output, \
                patch.object(core, "expected_cases", return_value={"a#b"}):
            root = Path(tmp)
            (root / "TEST-a.xml").write_text(
                '<testsuite><testcase classname="a" name="b"><failure>IO error</failure></testcase></testsuite>')
            with self.assertRaises(SystemExit):
                core.verify(root, 37)
            self.assertIn("failure: a.b IO error", output.getvalue())
            self.assertNotIn("Missing suite or case", output.getvalue())

    def test_rolling_statistics_count_each_attempt_once_and_exclude_skips(self):
        with tempfile.TemporaryDirectory() as tmp, contextlib.redirect_stdout(io.StringIO()):
            root = Path(tmp)
            cache = root / "history.json"
            cache.write_text("bad cache")
            for i in [*range(31), 30]:
                outcome = "<failure/>" if i == 30 else ""
                (root / "TEST-a.xml").write_text(
                    f'<testsuite><testcase classname="a" name="b" time="{i}">{outcome}</testcase>'
                    '<testcase classname="a" name="skip"><skipped/></testcase></testsuite>')
                history.record(root, cache, str(i))
            row, = json.loads((root / "case-statistics.json").read_text())
            self.assertEqual(row, {"case": "a#b", "runs": 30, "failures": 1, "timeouts": 0, "failure_rate": 1/30,
                                   "p50": 15.5, "p95": 29, "max": 30})

    def test_timeout_without_xml_fails_and_is_counted_only_for_a_connected_device(self):
        with tempfile.TemporaryDirectory() as tmp, contextlib.redirect_stdout(io.StringIO()), \
                patch.dict(os.environ, GITHUB_RUN_ID="1", GITHUB_RUN_ATTEMPT="1"):
            root = Path(tmp)
            marker = root / "tests-started"
            marker.touch()
            cache = root / "history.json"
            for state in ("offline", "device"):
                marker.with_suffix(".timeout").write_text(json.dumps({
                    "case": "a#b", "elapsed": 182, "state": state,
                }))
                with self.assertRaisesRegex(SystemExit, "Watchdog timeout"):
                    core.main(["37", tmp, "--started", str(marker), "--history", str(cache)])
                self.assertEqual(cache.exists(), state == "device")
            row, = json.loads((root / "case-statistics.json").read_text())
            self.assertEqual((row["timeouts"], row["failures"], row["max"]), (1, 1, 182))
            self.assertFalse(list(root.glob("TEST-*.xml")))

    def test_stale_reports_never_enter_history(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            report = root / "TEST-old.xml"
            report.touch()
            os.utime(report, (1, 1))
            (root / "started").touch()
            with self.assertRaisesRegex(SystemExit, "stale"):
                core.main(["37", tmp, "--started", str(root / "started"), "--history", str(root / "history")])
            self.assertFalse((root / "history").exists())
