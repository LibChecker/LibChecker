"""Adapters for LibChecker's benchmark reports. Keep raw samples in the source artifact."""
import csv
import hashlib
import io
import json
import math
from pathlib import Path
import re
import statistics
import sys

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / ".github/scripts"))
from compare_benchmarks import measurements
from record_benchmarks import PACKAGE

GMS = "com.google.android.gms"
AUTO = "com.google.android.projection.gearhead"
YOUTUBE = "com.google.android.youtube"

# A missing package selector means the workload depends on the installed inventory.
MACRO = {
    "startup.cold": ("StartupBenchmark", "coldStartupToHome", ()),
    "list.scroll": ("AppListBenchmark", "scrollHomeAppList", ()),
    "list.fling": ("AppListBenchmark", "flingAndJumpHomeAppList", ()),
    "list.search": ("AppListBenchmark", "searchGooglePlayServices", ()),
    "list.return": ("AppListBenchmark", "returnFromFilteredAppDetailKeepsFilteredList", ()),
    "detail.auto": ("AppDetailBenchmark", "openAndroidAutoDetail", ()),
    "detail.auto.cold": ("AppDetailBenchmark", "coldOpenAndroidAutoDetail", (AUTO,)),
    "detail.gms": ("AppDetailBenchmark", "openGooglePlayServicesDetail", (GMS,)),
    "detail.gms.cold": ("AppDetailBenchmark", "coldOpenGooglePlayServicesDetail", (GMS,)),
    "detail.gms.native": ("AppDetailBenchmark", "scrollGooglePlayServicesNativeList", (GMS,)),
    "detail.gms.tabs": ("AppDetailBenchmark", "switchGooglePlayServicesDetailTabs", (GMS,)),
    "detail.youtube": ("AppDetailBenchmark", "openYouTubeDetail", (YOUTUBE,)),
    "detail.repeat": ("AppDetailBenchmark", "repeatedDetailAndReturn", ()),
    "chart.16kb": ("ChartBenchmark", "show16KBPageSizeChart", ()),
    "statistics.reference": ("StatisticsBenchmark", "coldOpenStatisticsReference", ()),
    "snapshot.capture": ("SnapshotBenchmark", "captureInstalledApps", ()),
}
TESTS = {
    "chart.kotlin": "domain.statistics.chart.KotlinChartPerformanceTest#measureInstalledAppCohort",
    "snapshot.room": "database.HistoricalSnapshotComparisonInstrumentedTest#liveComparisonReadsOnlyCandidateRowsAndCacheBodies",
    "features.filters": "utils.extensions.PackageFeaturesTest#singleFeatureProbesMatchIndependentFullScansOnInstalledApk",
}
ZIP = ("exact_entry_lookup", "feature_style_zip_scan", "cold_archive_staging",
       "cached_archive_staging", "central_directory_offset_batch", "apks_outer_archive_write",
       "sha256_memory_strategy", "eocd_search")


def digest(data):
    return hashlib.sha256(data).hexdigest()


def selector(name):
    owner, method, _ = MACRO[name]
    return f"{PACKAGE}.{owner}#{method}"


def macro(report):
    context = report["context"]
    build = context["build"]
    if not build["model"] or not build["fingerprint"]:
        raise ValueError("Missing device model or build fingerprint")
    facts = {"model": build["model"], "os": build["fingerprint"]}
    # Jetpack records the installed package's dexopt status, separately from
    # the CompilationMode requested by the benchmark method.
    for key, field in (("artMainlineVersion", "art"), ("compilationMode", "reportedCompilation")):
        if context.get(key) is not None:
            facts[field] = str(context[key])
    names = {selector(name): name for name in MACRO}
    cases = {}
    scenarios = set()
    for case in report["benchmarks"]:
        key = (case["className"], case["name"], json.dumps(case.get("params", {}), sort_keys=True))
        if key in scenarios:
            raise ValueError(f"Duplicate macrobenchmark {key}")
        scenarios.add(key)
        values = measurements({"benchmarks": [case]})
        for (owner, method, params, metric, stat), value in values.items():
            name = names[f"{owner}#{method}"]
            prefix = "" if params == "{}" else params + " "
            cases.setdefault(name, {})[f"{prefix}{metric} {stat}"] = value
    return cases, facts, None


def zip_report(text):
    cases = {}
    for row in csv.DictReader(io.StringIO(text)):
        name = "zip." + row["scenario"]
        if name in cases:
            raise ValueError(f"Duplicate {name}")
        cases[name] = {"after_ms": float(row["after_ms"]), "before_ms": float(row["before_ms"])}
    if set(cases) != {"zip." + name for name in ZIP}:
        raise ValueError("Incomplete or unknown ZIP suite")
    return cases, {}, None


def instrumentation(text):
    if not re.search(r"^OK \([1-9]\d* tests?\)$", text, re.M) or re.search(
        r"^INSTRUMENTATION_STATUS_CODE: -|FAILURES!!!|INSTRUMENTATION_FAILED", text, re.M
    ):
        raise ValueError("Expected successful raw am instrument -w -r output")
    cases = {}
    groups = re.findall(r"KOTLIN_PERF GROUPS (.+)", text)
    if "KOTLIN_PERF" in text:
        cohorts = re.findall(r"KOTLIN_PERF COHORT (.+)", text)
        samples = re.findall(r"KOTLIN_PERF RESULT variant=(\w+) round=(\d+) mode=(\w+) ms=(\S+)", text)
        if len(cohorts) != 1 or len(groups) != 1 or len(samples) != 18:
            raise ValueError("Incomplete Kotlin chart report")
        times = {(variant, mode, int(i)): float(ms) for variant, i, mode, ms in samples}
        if not all(valid(value) for value in times.values()):
            raise ValueError("Invalid Kotlin timing")
        cases["chart.kotlin"] = {
            f"{variant}.{mode}.ms": statistics.median(times[variant, mode, i] for i in range(3))
            for variant in ("before", "serial", "after") for mode in ("cold", "warm")
        }

    for label, name, sizes, count, fields in (
        ("live_snapshot_room", "snapshot.room", [0, 20, 200, 500, 1000, 1500, 2000], 6,
         ["wallUs", "fullRows", "cacheRows"]),
        ("feature_filters", "features.filters", [6], 4, ["wallUs", "archives", "lists", "dexStreams"]),
    ):
        rows = [dict(item.split("=", 1) for item in line.split())
                for line in re.findall(rf"LCBench scenario={label} (.+)", text)]
        if not rows:
            continue
        if label == "live_snapshot_room" and any(row["packages"] != "2000" for row in rows):
            raise ValueError("Unexpected Room fixture")
        if len(rows) != len(sizes) * count * 2:
            raise ValueError(f"Incomplete {label} samples")
        index = {(int(row.get("changed", row.get("queries"))), row["path"], int(row["pair"])): row
                 for row in rows}
        cases[name] = {
            f"{size}.{path}.{field}": statistics.median(
                int(index[size, path, i][field]) for i in range(1, count + 1)
            )
            for size in sizes for path in ("baseline", "optimized") for field in fields
        }
    if groups:
        if len(cases) != 1:
            raise ValueError("Import Kotlin chart separately to preserve its cohort")
        return cases, {"cohort": digest(cohorts[0].encode())}, digest(groups[0].encode())
    return cases, {}, None


def parse(kind, raw):
    text = raw.decode("utf-8-sig").replace("\r\n", "\n")
    if kind == "zip":
        result = zip_report(text)
    elif kind == "instrumentation":
        result = instrumentation(text)
    elif kind == "macro":
        result = macro(json.loads(text))
    else:
        report = json.loads(text)
        cases = {}
        for name, metrics in report["scenarios"].items():
            if not re.fullmatch(r"[\w.-]+", name):
                raise ValueError(f"Invalid scenario {name}")
            cases[name] = {}
            for key, value in metrics.items():
                if isinstance(value, list):
                    if not value or not all(valid(v) for v in value):
                        raise ValueError(f"Invalid samples for {key}")
                    value = statistics.median(value)
                cases[name][key] = value
        result = cases, {}, report.get("output")
    if not result[0]:
        raise ValueError("Empty report")
    for metrics in result[0].values():
        if not metrics or not all(key.strip() and valid(value) for key, value in metrics.items()):
            raise ValueError("Missing or non-finite measurements")
    return result


def valid(value):
    return type(value) in (int, float) and math.isfinite(value)
