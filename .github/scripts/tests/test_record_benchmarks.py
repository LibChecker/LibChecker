import contextlib
import io
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from compare_benchmarks import measurements
from record_benchmarks import record


class BenchmarkHistoryTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.duration = 100
        self.status = "OK (1 test)"
        self.calls = []
        self.name = "scroll"
        self.reports = {}
        self.write_report = True

    def adb(self, command, **kwargs):
        self.calls.append(command)
        if "pull" in command:
            if command[-2] not in self.reports:
                raise FileNotFoundError(command[-2])
            Path(command[-1]).write_text(self.reports[command[-2]])
        else:
            output_dir = (
                command[command.index("additionalTestOutputDir") + 1]
                if "additionalTestOutputDir" in command
                else "/sdcard/Android/media/com.absinthe.libchecker.macrobenchmark"
            )
            report = {
                "context": {"build": {"model": "Pixel", "fingerprint": "build"}},
                "benchmarks": [{
                    "className": "Home", "name": self.name,
                    "metrics": {"startupMs": {"median": self.duration}},
                    "sampledMetrics": {"frameOverrunMs": {"runs": [[-1, 0], [2, -3]]}},
                }],
            }
            if self.write_report:
                self.reports[output_dir + "/com.absinthe.libchecker.macrobenchmark-benchmarkData.json"] = json.dumps(report)
            kwargs["stdout"].write(
                "INSTRUMENTATION_STATUS: class=Home\nINSTRUMENTATION_STATUS: test=scroll\n"
                "INSTRUMENTATION_STATUS: lcSample=returnToListMs=15\nINSTRUMENTATION_STATUS_CODE: 2\n"
                "INSTRUMENTATION_STATUS: lcSample=returnToListMs=25\nINSTRUMENTATION_STATUS_CODE: 2\n"
                f"INSTRUMENTATION_STATUS_CODE: 0\n{self.status}\n"
            )

    def capture(self):
        package = "versionName=2.5.6\nversionCode=42 minSdk=26\nflags=[ HAS_CODE ]"
        with (
            patch("record_benchmarks.subprocess.check_output", return_value=package),
            patch("record_benchmarks.subprocess.run", self.adb),
            contextlib.redirect_stdout(io.StringIO()),
        ):
            record("pixel", self.root, 10)

    def test_only_slow_scenarios_repeat_once_and_original_result_is_retained(self):
        self.capture()
        self.duration = 105
        self.capture()
        self.duration = 130
        self.capture()
        self.assertEqual(8, len(self.calls))
        self.assertIn("Home#scroll", self.calls[-2])
        runs = sorted(self.root.glob("pixel/*/complete.json"))
        self.assertEqual(3, len(runs))
        latest = runs[-1].parent
        target = json.loads((latest / "target.json").read_text())
        self.assertEqual(42, target["versionCode"])
        self.assertEqual(runs[-2].parent.name, target["baseline"])
        self.assertIn("130.000", (latest / "comparison.md").read_text())
        self.assertTrue((latest / "retry/comparison.md").exists())
        values = measurements(json.loads(runs[-1].read_text()))
        self.assertEqual(25, values[("Home", "scroll", "{}", "framesOverBudget", "percent")])
        self.assertEqual(20, values[("Home", "scroll", "{}", "returnToListMs", "median")])

    def test_failed_or_stale_report_cannot_become_baseline(self):
        self.status = "FAILURES!!!"
        with self.assertRaises(ValueError):
            self.capture()
        self.status = "OK (1 test)"
        self.name = "unrelated"
        with self.assertRaises(ValueError):
            self.capture()
        self.assertFalse(list(self.root.rglob("complete.json")))

    def test_success_without_fresh_output_cannot_reuse_the_same_scenarios(self):
        self.capture()
        self.write_report = False
        with self.assertRaises(FileNotFoundError):
            self.capture()
        self.assertEqual(1, len(list(self.root.rglob("complete.json"))))

    def test_debug_target_is_rejected_before_instrumentation(self):
        package = "versionName=dev\nversionCode=42\nflags=[ DEBUGGABLE HAS_CODE ]"
        with patch("record_benchmarks.subprocess.check_output", return_value=package):
            with self.assertRaises(ValueError):
                record("pixel", self.root, None)
        self.assertFalse((self.root / "pixel").exists())
