import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import ANY, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import core_android_tests as core
import managed_checks as checks


class ManagedChecksTest(unittest.TestCase):
    def test_single_build_keeps_distinct_ordered_filters(self):
        for platform in ("nt", "posix"):
            with self.subTest(platform=platform), patch("os.name", platform), patch("subprocess.run") as run:
                core.run_gradle(checks.APIS, ["--continue"])
                run.assert_called_once()
                command = run.call_args.args[0]
                self.assertIn("-Pandroid.testInstrumentationRunnerArguments.offline=true", command)
                for api in checks.APIS:
                    index = command.index(f":app:coreApi{api}FossDebugAndroidTest")
                    self.assertEqual(command[index + 1], "--rerun")
                    key = f"android.testInstrumentationRunnerArguments.core{api}"
                    if platform == "nt":
                        value = run.call_args.kwargs["env"][f"ORG_GRADLE_PROJECT_{key}"]
                    else:
                        value, = [arg.split("=", 1)[1] for arg in command if arg.startswith(f"-P{key}=")]
                    self.assertEqual(value.split(","), core.selectors(api))

    def test_stale_or_missing_reports_and_failed_build_block_restore(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(checks, "RESULTS", Path(tmp)), \
                patch.object(checks, "verify") as verify, patch.object(checks, "restore") as restore, \
                patch.object(checks, "run_gradle", return_value=0) as build:
            for api in checks.APIS:
                directory = Path(tmp) / f"coreApi{api}"
                directory.mkdir()
                report = directory / "TEST-results.xml"
                report.touch()
                os.utime(report, (1, 1))
            self.assertNotEqual(checks.main(["--both"]), 0)
            verify.assert_not_called()
            report.unlink()
            with patch("time.time_ns", return_value=0):
                self.assertNotEqual(checks.main(["--both"]), 0)
                report.touch()
                build.return_value = 1
                self.assertNotEqual(checks.main(["--both"]), 0)
            restore.assert_not_called()

    def test_default_runs_only_api_29_including_restore(self):
        with patch.object(checks, "run_core", return_value=0) as core_run, patch.object(checks, "restore") as restore:
            self.assertEqual(checks.main([]), 0)
            core_run.assert_called_once_with((29,), ANY)
            restore.assert_called_once_with(29)

    def test_fresh_device_allows_overlap_but_restore_cannot_mask_core_failure(self):
        from threading import Event

        restored = Event()
        # A freshly touched file can predate time.time_ns() on a coarse filesystem.
        # Use the same whole-second timestamp for the run and its log.
        started_ns = 1_700_000_000_000_000_000

        def core_run(apis, started):
            marker = checks.RESULTS / "coreApi29/logcat-example.AppListPreparationInstrumentedTest-first.txt"
            marker.parent.mkdir()
            marker.touch()
            os.utime(marker, ns=(started, started))
            self.assertTrue(restored.wait(5))
            return 1

        with tempfile.TemporaryDirectory() as tmp, patch.object(checks, "RESULTS", Path(tmp)), \
                patch("time.time_ns", return_value=started_ns), \
                patch.object(checks, "run_core", side_effect=core_run), \
                patch.object(checks, "restore", side_effect=lambda api: restored.set()) as restore:
            self.assertNotEqual(checks.main([]), 0)
            restore.assert_called_once_with(29)

    def test_missing_marker_falls_back_to_serial_and_never_uses_failed_build(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(checks, "RESULTS", Path(tmp)), \
                patch.object(checks, "run_core", side_effect=[1, 0]), patch.object(checks, "restore") as restore:
            self.assertNotEqual(checks.main([]), 0)
            restore.assert_not_called()
            self.assertEqual(checks.main([]), 0)
            restore.assert_called_once_with(29)

    def test_old_device_log_does_not_start_restore_during_build(self):
        from concurrent.futures import Future

        with tempfile.TemporaryDirectory() as tmp, patch.object(checks, "RESULTS", Path(tmp)):
            marker = Path(tmp) / "coreApi29/logcat-example.AppListPreparationInstrumentedTest-first.txt"
            marker.parent.mkdir()
            marker.touch()
            core = Future()
            with patch.object(checks, "wait", side_effect=lambda *_args, **_kwargs: core.set_result(0)) as wait:
                checks.wait_for_device(core, 29, marker.stat().st_mtime_ns + 1)
            wait.assert_called_once()

    def test_serial_never_starts_restore_before_a_successful_suite(self):
        with patch.object(checks, "wait_for_device") as wait, patch.object(checks, "restore") as restore, \
                patch.object(checks, "run_core", side_effect=[1, 0]):
            self.assertNotEqual(checks.main(["--serial"]), 0)
            restore.assert_not_called()
            self.assertEqual(checks.main(["--serial"]), 0)
            restore.assert_called_once_with(29)
            wait.assert_not_called()

    def test_both_restore_results_are_required(self):
        def restore(api):
            if api == 29:
                raise RuntimeError("restore failed")

        with patch.object(checks, "run_core", return_value=0), patch.object(checks, "restore", side_effect=restore) as run:
            self.assertNotEqual(checks.main(["--both"]), 0)
            self.assertCountEqual([call.args[0] for call in run.call_args_list], checks.APIS)


class RestoreTimingTest(unittest.TestCase):
    def test_timeout_identifies_the_stage_and_still_fails(self):
        import contextlib
        import io
        import subprocess
        from database_restore import stage

        log = io.StringIO()
        with contextlib.redirect_stdout(log), self.assertRaises(subprocess.TimeoutExpired):
            with stage("test-device", "Install APK"):
                self.assertIn("START Install APK", log.getvalue())
                raise subprocess.TimeoutExpired("adb", 120)
        self.assertIn("FAILED Install APK", log.getvalue())
        self.assertNotIn("DONE", log.getvalue())


class SnapshotHeapTest(unittest.TestCase):
    def test_api29_uses_the_gradle_abi_when_both_images_are_present(self):
        import database_restore as db

        with tempfile.TemporaryDirectory() as tmp:
            avds = Path(tmp)
            for abi in ("x86", "x86_64"):
                (avds / f"dev29_google_apis_{abi}_Pixel_2.ini").touch()
            for hosted, abi in (("true", "x86_64"), ("false", "x86")):
                with patch.dict(os.environ, GITHUB_ACTIONS=hosted):
                    self.assertEqual(db.managed_image(avds, "29").stem, f"dev29_google_apis_{abi}_Pixel_2")

    def test_api37_cold_boot_requires_phone_and_16k_before_install(self):
        import database_restore as db
        import subprocess

        with tempfile.TemporaryDirectory() as tmp, patch.dict(os.environ, ANDROID_AVD_HOME=tmp, ANDROID_HOME=tmp), \
                patch("sys.platform", "linux"), patch("subprocess.Popen") as emulator, \
                patch("subprocess.check_output") as adb, patch("subprocess.run") as probe, \
                patch("time.sleep"), patch.object(db, "verify") as verify:
            (Path(tmp) / "dev37_test.ini").touch()
            emulator.return_value.poll.return_value = None
            probe.side_effect = [
                subprocess.CompletedProcess([], 0, "1\nService phone: not found\n"),
                subprocess.CompletedProcess([], 0, "1\nService phone: found\n"),
            ]
            adb.side_effect = ["", "37\n16384\n"]
            db.verify_managed("37")
            args = emulator.call_args.args[0]
            self.assertIn("-read-only", args)
            self.assertIn("-no-snapshot", args)
            self.assertEqual(probe.call_count, 2)
            self.assertIn("service check phone", probe.call_args.args[0][-1])
            verify.assert_called_once_with("emulator-5582", heap_only=False)
            for wrong in ("37\n4096\n", "36\n16384\n"):
                verify.reset_mock()
                emulator.reset_mock()
                probe.side_effect = [subprocess.CompletedProcess([], 0, "1\nService phone: found\n")]
                adb.side_effect = ["", wrong, ""]
                with self.assertRaisesRegex(RuntimeError, "16 KB"):
                    db.verify_managed("37")
                verify.assert_not_called()
                emulator.assert_called_once()

    def test_windows_shutdown_targets_only_the_launched_avd(self):
        import database_restore as db
        import subprocess

        with tempfile.TemporaryDirectory() as tmp, patch.dict(os.environ, ANDROID_AVD_HOME=tmp, ANDROID_HOME=tmp), \
                patch("sys.platform", "win32"), patch("subprocess.Popen") as emulator, \
                patch("subprocess.check_output", return_value=""), patch("subprocess.run") as run, \
                patch.object(db, "verify", return_value=0):
            (Path(tmp) / "dev29_test.ini").touch()
            emulator.return_value.poll.return_value = None
            for avd in ("dev29_test", "another_device"):
                run.reset_mock()
                run.side_effect = [
                    subprocess.CompletedProcess([], 0, "1"),
                    subprocess.CompletedProcess([], 0, f"{avd}\nOK\n"),
                    subprocess.CompletedProcess([], 0),
                ]
                self.assertEqual(db.verify_managed("29", heap_only=True), 0)
                commands = [call.args[0] for call in run.call_args_list if call.args[0][-1] == "kill"]
                expected = [["adb", "-s", "emulator-5584", "emu", "kill"]] if avd == "dev29_test" else []
                self.assertEqual(commands, expected)

    def test_install_failure_requires_system_server_16_mib_crash_during_heap_preflight(self):
        import database_restore as db
        import subprocess

        crash = ("12-29 11:17:14.224  1905  2712 I am_crash: [1905,0,system_server,-1,"
                 "java.lang.OutOfMemoryError,Failed to allocate a 40 byte allocation, "
                 "target footprint 15728664, growth limit 16777216,TransportStats.java,37]")
        failed = subprocess.CalledProcessError(224, ["adb", "install"])
        with tempfile.TemporaryDirectory() as tmp, patch.dict(os.environ, ANDROID_AVD_HOME=tmp, ANDROID_HOME=tmp), \
                patch("subprocess.Popen") as emulator, patch("subprocess.check_output") as adb, \
                patch("subprocess.run") as boot, patch.object(db, "verify", side_effect=failed):
            (Path(tmp) / "dev29_test.ini").touch()
            emulator.return_value.poll.return_value = None
            boot.return_value.returncode = 0
            boot.return_value.stdout = "1"
            adb.side_effect = ["", crash]
            self.assertEqual(db.verify_managed("29", heap_only=True), 16)
            emulator.return_value.terminate.assert_called_once()
            for heap_only, log in [
                (False, crash),
                (True, crash.replace("system_server", "com.absinthe.libchecker.debug")),
                (True, crash.replace("16777216", "167772160")),
                (True, crash.replace("OutOfMemoryError", "IllegalStateException")),
                (True, "INSTALL_FAILED_INSUFFICIENT_STORAGE"),
            ]:
                with self.subTest(heap_only=heap_only, log=log):
                    adb.side_effect = ["", log]
                    with self.assertRaises(subprocess.CalledProcessError):
                        db.verify_managed("29", heap_only=heap_only)

    def test_only_confirmed_fallback_heap_allows_snapshot_replacement(self):
        from database_restore import heap_status

        def report(mib):
            return f"INSTRUMENTATION_RESULT: heapBytes={mib * 1024 * 1024}\nINSTRUMENTATION_CODE: -1\n"

        self.assertEqual(heap_status(report(16)), 16)
        self.assertEqual(heap_status(report(512)), 0)
        for invalid in ("", "INSTRUMENTATION_CODE: -1", report(16).replace("CODE: -1", "CODE: 0")):
            with self.assertRaises(RuntimeError):
                heap_status(invalid)

    def test_lingering_probe_does_not_block_or_receive_restore(self):
        import database_restore as db

        with tempfile.TemporaryDirectory() as tmp, patch.dict(os.environ, ANDROID_AVD_HOME=tmp, ANDROID_HOME=tmp), \
                patch("subprocess.Popen") as emulator, patch("subprocess.check_output") as devices, \
                patch("subprocess.run") as boot, patch.object(db, "verify") as verify:
            (Path(tmp) / "dev29_test.ini").touch()
            emulator.return_value.poll.return_value = None
            boot.return_value.returncode = 0
            boot.return_value.stdout = "1"
            devices.return_value = ""
            db.verify_managed("29", heap_only=True)
            self.assertIn("-no-snapshot-save", emulator.call_args.args[0])
            self.assertNotIn("-no-snapshot", emulator.call_args.args[0])
            serial = verify.call_args.args[0]
            verify.assert_called_once_with(serial, heap_only=True)
            devices.return_value = f"{serial}\toffline\n"
            db.verify_managed("29")
            self.assertNotEqual(serial, verify.call_args.args[0])
            self.assertFalse(verify.call_args.kwargs["heap_only"])


class DeviceChecksTest(unittest.TestCase):
    def test_device_verification_rejects_partial_skipped_and_crashed_runs(self):
        import device_checks

        output = (
            "INSTRUMENTATION_STATUS: class=example.Test\n"
            "INSTRUMENTATION_STATUS: test=method\n"
            "INSTRUMENTATION_STATUS_CODE: 0\n"
            "OK (1 test)\nINSTRUMENTATION_CODE: -1\n"
        )
        with patch.object(device_checks, "expected_cases", return_value={"example.Test#method"}):
            device_checks.verify_output(output, 37)
            device_checks.verify_output("INSTRUMENTATION_STATUS: stream=timing\nINSTRUMENTATION_STATUS_CODE: 0\n" + output, 37)
            for invalid in (output.replace("method", "other"), output.replace("CODE: 0", "CODE: -3"),
                            output.replace("CODE: -1", "CODE: 0"), output.replace("OK (1 test)", "OK (2 tests)")):
                with self.assertRaises(SystemExit):
                    device_checks.verify_output(invalid, 37)

    def test_phone_reconnect_does_not_repeat_install_or_instrumentation(self):
        import device_checks
        import subprocess

        with tempfile.TemporaryDirectory() as tmp, patch.object(device_checks, "ROOT", Path(tmp)), \
                patch("subprocess.check_output", side_effect=["37", "", "4096", "Success", "Success", ""]), \
                patch("time.sleep"), patch.object(device_checks, "verify_output") as verify:
            for folder in ("foss/debug", "androidTest/foss/debug"):
                directory = Path(tmp) / "app/build/outputs/apk" / folder
                directory.mkdir(parents=True)
                (directory / "test.apk").touch()
            calls = []
            polls = iter([(1, ""), (0, "LC_EXIT=0\n")])

            def run(args, **kwargs):
                calls.append(args)
                if "tail" in args:
                    code, output = next(polls)
                    return subprocess.CompletedProcess(args, code, output)
                if "pull" in args:
                    Path(args[-1]).write_text("output\nLC_EXIT=0\n")
                if args[-1] == "sh":
                    self.assertIn(",".join(core.selectors(37)).encode(), kwargs["input"])
                return subprocess.CompletedProcess(args, 0)

            with patch("subprocess.run", side_effect=run):
                device_checks.run("phone")
            self.assertEqual(sum(args[-1] == "sh" for args in calls), 1)
            self.assertEqual(sum("tail" in args for args in calls), 2)
            verify.assert_called_once_with("output\n", 37)

    def test_future_devices_keep_screenshot_and_migration_requirements(self):
        self.assertTrue(core.expected_cases(37) <= core.expected_cases(38))
