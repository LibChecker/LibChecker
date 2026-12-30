import contextlib
import copy
import io
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from compare_benchmarks import compare


class BenchmarkComparisonTest(unittest.TestCase):
    def setUp(self):
        self.before = {
            "context": {"build": {"model": "Pixel", "fingerprint": "build"}},
            "benchmarks": [{
                "className": "Home",
                "name": "scroll",
                "metrics": {"startupMs": {"median": 100}},
                "sampledMetrics": {"overrunMs": {"P50": -10, "P95": 0, "P99": 5}},
            }],
        }
        self.after = copy.deepcopy(self.before)

    def test_reports_signed_changes_and_zero_baseline(self):
        self.after["benchmarks"][0]["sampledMetrics"]["overrunMs"].update(P50=-8, P95=3)
        with contextlib.redirect_stdout(io.StringIO()) as output:
            compare(self.before, self.after)
        self.assertIn("+20.0%", output.getvalue())
        self.assertIn("+3.000 absolute", output.getvalue())
        self.assertIn("startupMs median", output.getvalue())

    def test_rejects_different_device_build(self):
        self.after["context"]["build"]["fingerprint"] = "other"
        with self.assertRaises(ValueError):
            compare(self.before, self.after)

    def test_rejects_different_compilation_mode(self):
        self.after["context"]["compilationMode"] = "speed"
        with self.assertRaises(ValueError):
            compare(self.before, self.after)

    def test_rejects_duplicate_frame_measurements(self):
        case = {
            "className": "Home",
            "name": "scroll",
            "sampledMetrics": {"frameOverrunMs": {"runs": [[1, -1]]}},
        }
        self.before["benchmarks"] = [case, copy.deepcopy(case)]
        with self.assertRaisesRegex(ValueError, "Duplicate measurement"):
            compare(self.before, self.after)

    def test_rejects_missing_percentiles_and_empty_reports(self):
        del self.after["benchmarks"][0]["sampledMetrics"]
        with self.assertRaises(ValueError):
            compare(self.before, self.after)
        self.after["benchmarks"] = []
        with self.assertRaises(ValueError):
            compare(self.before, self.after)
