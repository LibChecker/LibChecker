"""Offline contracts for performance/perf.py, also run in workflow-script CI."""
import json
from pathlib import Path
import re
import sys
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / "performance"))
from collectors import MACRO, TESTS, ZIP, parse, selector
from history import History
from runner import environment


class HistoryTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.home = Path(directory.name)
        self.store = History(self.home)
        self.addCleanup(self.store.db.close)
        self.context = dict(device="pixel", os="android", variant="FossBenchmark", version="1",
                            dataset="apps", art="42", compilation="None")

    def save(self, data, kind="custom", **context):
        source = self.home / "input.json"
        source.write_text(json.dumps(data))
        return self.store.record(kind, source, {**self.context, **context}, {})

    def test_full_macro_then_one_method_preserves_other_approvals(self):
        def macro(names, duration):
            cases = []
            for name in names:
                owner, method = selector(name).split("#")
                cases.append(dict(className=owner, name=method,
                                  metrics={"timeMs": {"median": duration}},
                                  sampledMetrics={"frameOverrunMs": {"runs": [[-1, 2]], "P95": 2}}))
            return self.save(dict(context={"build": {"model": "Pixel", "fingerprint": "android"}},
                                  benchmarks=cases), "macro")

        first, _ = macro(MACRO, 100)
        self.store.promote(first)
        macro(["detail.gms"], 120)
        last, report = macro(["detail.gms"], 110)
        self.assertIn("+10.00%", report)
        self.assertIn("framesOverBudget percent", report)
        self.assertNotIn("list.scroll", report)
        self.store.promote(last)
        for name in MACRO:
            row, state = self.store.baseline(name, "macro", self.context)
            self.assertEqual("approved", state)
            self.assertEqual(last if name == "detail.gms" else first, row["id"])

    def test_unapproved_fallback_and_invalidations(self):
        data = {"scenarios": {"dex": {"time": [1, 2, 30]}}}
        first, _ = self.save(data)
        second, report = self.save({"scenarios": {"dex": {"time": 3}}})
        self.assertIn("+50.00%", report)
        self.assertIn("unapproved", report)
        self.assertIn(first, report)
        self.assertNotEqual(first, second)
        for key in self.context:
            _, report = self.save(data, **{key: "different"})
            self.assertIn("incompatible", report)
            self.assertNotIn("| Metric", report)
        self.assertEqual(second, self.store.baseline("dex", "custom", self.context)[0]["id"])

    def test_output_metric_changes_and_nonfinite_samples(self):
        key, _ = self.save({"scenarios": {"dex": {"ms": 5}}, "output": "a"})
        self.store.promote(key)
        _, report = self.save({"scenarios": {"dex": {"ms": 1}}, "output": "b"})
        self.assertIn("OUTPUT MISMATCH", report)
        self.assertNotIn("| Metric", report)
        _, report = self.save({"scenarios": {"dex": {"us": 1}}, "output": "a"})
        self.assertIn("Metric set changed", report)
        for invalid in [[], True, [1, float("inf")], float("nan")]:
            with self.assertRaises(ValueError):
                self.save({"scenarios": {"dex": {"ms": invalid}}})
        self.assertEqual(3, len(self.store.rows()))

    def test_legacy_artifact_deduplicated_and_cannot_be_promoted(self):
        path = self.home / "zip.csv"
        path.write_text("scenario,before_ms,after_ms,change_percent\n" +
                        "".join(f"{name},1,2,100\n" for name in ZIP))
        run, report = self.store.record("zip", path, {}, {})
        self.assertEqual((run, report), self.store.record("zip", path, {}, {}))
        self.assertEqual(len(ZIP), len(self.store.rows()))
        self.assertEqual(path.read_bytes(), (self.home / self.store.rows()[0]["artifact"]).read_bytes())
        with self.assertRaises(ValueError):
            self.store.promote(run)
        with self.assertRaises(ValueError):
            parse("zip", path.read_bytes().split(b"eocd_search")[0])

    def test_registry_tracks_real_benchmarks(self):
        actual = set()
        for path in (ROOT / "macrobenchmark/src/main").rglob("*Benchmark.kt"):
            for method in re.findall(r"@Test\s+(?:@OptIn\(.*\)\s+)?fun (\w+)", path.read_text()):
                actual.add((path.stem, method))
        self.assertEqual(actual, {(owner, method) for owner, method, _ in MACRO.values()})
        for test in TESTS.values():
            owner, method = test.split("#")
            path, = (ROOT / "app/src/androidTest").rglob(owner.split(".")[-1] + ".kt")
            self.assertIn(f"fun {method}(", path.read_text())

    def test_workload_is_scoped_to_affected_packages(self):
        def dataset(scenario, youtube):
            inventory = f"package:com.google.android.gms versionCode:1\npackage:com.google.android.youtube versionCode:{youtube}"
            with patch("runner.command", side_effect=["package:com.android.art versionCode:42",
                                                      inventory, "android", "120"]):
                return environment(scenario, "pixel", "cold")[1]["dataset"]
        self.assertEqual(dataset("detail.gms", 1), dataset("detail.gms", 2))
        for name in ("detail.youtube", "list.scroll"):
            self.assertNotEqual(dataset(name, 1), dataset(name, 2))

    def test_instrumentation_validates_samples_and_completion(self):
        lines = ["KOTLIN_PERF COHORT a:1", "KOTLIN_PERF GROUPS [(1, [a])]"]
        lines += [f"KOTLIN_PERF RESULT variant={variant} round={i} mode={mode} ms={i}.25"
                  for variant in ("before", "after", "serial") for mode in ("cold", "warm") for i in range(3)]
        log = "\n".join(lines) + "\nOK (1 test)"
        cases, facts, output = parse("instrumentation", log.encode())
        self.assertEqual(1.25, cases["chart.kotlin"]["after.cold.ms"])
        self.assertTrue(facts["cohort"] and output)
        for broken in (log.replace("OK", "FAILED"), log.replace("round=2", "round=1")):
            with self.assertRaises((KeyError, ValueError)):
                parse("instrumentation", broken.encode())

    def test_paired_room_and_feature_samples(self):
        rows = [f"LCBench scenario=live_snapshot_room packages=2000 changed={size} pair={i} "
                f"path={path} wallUs={i} fullRows=2 cacheRows=2"
                for size in [0, 20, 200, 500, 1000, 1500, 2000] for i in range(1, 7)
                for path in ["baseline", "optimized"]]
        rows.extend(f"LCBench scenario=feature_filters package=app queries=6 pair={i} "
                    f"path={path} wallUs={i} archives=2 lists=2 dexStreams=1"
                    for i in range(1, 5) for path in ["baseline", "optimized"])
        log = "\n".join(rows) + "\nOK (2 tests)"
        cases, _, _ = parse("instrumentation", log.encode())
        self.assertEqual(3.5, cases["snapshot.room"]["20.optimized.wallUs"])
        self.assertEqual(2.5, cases["features.filters"]["6.baseline.wallUs"])
        with self.assertRaises(ValueError):
            parse("instrumentation", log.split("\n", 1)[1].encode())

    def test_recorded_macro_uses_one_method_and_preserves_log(self):
        from types import SimpleNamespace
        from runner import run

        def collect(serial, directory, methods):
            self.assertEqual("pixel", serial)
            self.assertEqual({selector("detail.gms")}, methods)
            directory.mkdir()
            owner, method = selector("detail.gms").split("#")
            case = dict(className=owner, name=method, metrics={"timeMs": {"median": 3}})
            report = dict(context=dict(build=dict(model="Pixel", fingerprint="android"),
                                       compilationMode="verify", artMainlineVersion=42), benchmarks=[case])
            (directory / "benchmark.json").write_text(json.dumps(report))
            (directory / "instrumentation.log").write_text("verified")

        args = SimpleNamespace(scenario="detail.gms", serial="pixel", workload="test", allow_jetpack_media=False)
        with self.assertRaises(ValueError):
            run(self.store, args)
        args.allow_jetpack_media = True
        with patch("runner.collect", collect), patch("runner.revision", return_value={"git": "abc"}), \
                patch("runner.environment", return_value=("macro", self.context, {})):
            key, _ = run(self.store, args)
        self.assertEqual("verified", (self.home / "artifacts" / key / "instrumentation.log").read_text())

    def test_failed_device_run_and_conflicting_import_leave_no_results(self):
        from types import SimpleNamespace
        from runner import run

        def failed(command, stdout, check):
            self.assertIn("com.absinthe.libchecker." + TESTS["snapshot.room"], command)
            stdout.write(b"INSTRUMENTATION_STATUS_CODE: -2\nOK (1 test)\n")

        args = SimpleNamespace(scenario="snapshot.room", serial="pixel", workload="test")
        with patch("runner.subprocess.run", failed), patch("runner.revision", return_value={}), \
                patch("runner.environment", return_value=("instrumentation", self.context, {})):
            with self.assertRaisesRegex(ValueError, "successful"):
                run(self.store, args)
        owner, method = selector("detail.gms").split("#")
        case = dict(className=owner, name=method, metrics={"timeMs": {"median": 3}})
        with self.assertRaisesRegex(ValueError, "conflicts"):
            self.save(dict(context=dict(build=dict(model="Pixel", fingerprint="other")), benchmarks=[case]), "macro")
        self.assertFalse(self.store.rows())

    def test_reported_dexopt_status_is_independent_of_requested_compilation(self):
        owner, method = selector("detail.gms").split("#")
        case = dict(className=owner, name=method, metrics={"timeMs": {"median": 5}})

        def record(status):
            context = dict(build=dict(model="Pixel", fingerprint="android"), compilationMode=status)
            return self.save(dict(context=context, benchmarks=[case]), "macro")

        first, _ = record("verify")
        self.store.promote(first)
        self.assertIn("| Metric", record("verify")[1])
        changed = record("speed")[1]
        self.assertIn("Incompatible report fields: reportedCompilation", changed)
        self.assertNotIn("| Metric", changed)

    def test_attachment_cannot_overwrite_source_on_case_insensitive_hosts(self):
        source = self.home / "input.json"
        source.write_text('{"scenarios":{"dex":{"ms":1}}}')
        collision = self.home / "SOURCE.JSON"
        collision.write_text("other data")
        with self.assertRaisesRegex(ValueError, "reserved"):
            self.store.record("custom", source, self.context, {}, [collision])
        self.assertFalse(self.store.rows())
