"""Record the installed Pixel benchmark suite and compare consecutive runs."""

import argparse
import contextlib
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import statistics
import subprocess
from uuid import uuid4

from compare_benchmarks import compare, measurements


PACKAGE = "com.absinthe.libchecker.macrobenchmark"
RUNNER = f"{PACKAGE}/androidx.test.runner.AndroidJUnitRunner"
MEDIA = f"/sdcard/Android/media/{PACKAGE}"


def collect(serial, directory, methods):
    directory.mkdir(parents=True, exist_ok=False)
    adb = ["adb", "-s", serial]
    # A successful runner exit does not prove the fixed-name JSON was rewritten.
    output_dir = f"{MEDIA}/lc-{uuid4().hex}"
    print(f"Device reports and traces: {output_dir}")
    args = [
        "shell", "am", "instrument", "-w", "-r",
        "-e", "androidx.benchmark.output.enable", "true",
        "-e", "additionalTestOutputDir", output_dir,
    ]
    if methods:
        args.extend(["-e", "class", ",".join(sorted(methods))])
    log = directory / "instrumentation.log"
    with log.open("w") as output:
        subprocess.run(adb + args + [RUNNER], stdout=output, stderr=subprocess.STDOUT, check=True)
    result = log.read_text()
    if not re.search(r"^OK \([1-9]\d* tests?\)$", result, re.MULTILINE) or re.search(
        r"^INSTRUMENTATION_STATUS_CODE: -", result, re.MULTILINE
    ):
        raise ValueError(f"Failed, skipped or incomplete instrumentation. See {log}")
    target = directory / "benchmark.json"
    report_path = f"{output_dir}/{PACKAGE}-benchmarkData.json"
    subprocess.run(adb + ["pull", report_path, str(target)], check=True)
    report = json.loads(target.read_text())
    measurements(report)
    measured = {f'{case["className"]}#{case["name"]}': case for case in report["benchmarks"]}
    completed = set()
    samples = {}
    owner = method = None
    for line in result.splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: class="):
            owner = line.split("=", 1)[1]
        elif line.startswith("INSTRUMENTATION_STATUS: test="):
            method = line.split("=", 1)[1]
        elif line.startswith("INSTRUMENTATION_STATUS: lcSample="):
            _, name, value = line.split("=", 2)
            samples.setdefault(name, []).append(int(value))
        elif line == "INSTRUMENTATION_STATUS_CODE: 0" and owner and method:
            if not owner.endswith(".SettingsSmokeTest"):
                scenario = f"{owner}#{method}"
                completed.add(scenario)
                if scenario in measured:
                    metrics = measured[scenario].setdefault("metrics", {})
                    for name, values in samples.items():
                        metrics[name] = {"median": statistics.median(values), "runs": values}
            samples.clear()
            owner = method = None
    if measured.keys() != completed or (methods and methods != completed):
        raise ValueError(f"Instrumentation and JSON scenarios differ in {directory}")
    target.write_text(json.dumps(report, indent=2) + "\n")
    return report


def slower_methods(before, after, percent):
    current = measurements(after)
    methods = set()
    for key, old in measurements(before).items():
        owner, name, _, metric, statistic = key
        if not metric.lower().endswith(("ms", "kb")) and metric != "framesOverBudget":
            continue
        if statistic not in ("median", "P95", "P99", "percent"):
            continue
        if old != 0 and current[key] - old > abs(old) * percent / 100:
            methods.add(f"{owner}#{name}")
    return methods


def write_comparison(path, before, after):
    with path.open("w") as output, contextlib.redirect_stdout(output):
        compare(before, after)


def record(serial, history, retry_percent):
    root = history / serial
    previous = sorted(root.glob("*/complete.json"))
    run = root / datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%S.%fZ")
    package = subprocess.check_output(
        ["adb", "-s", serial, "shell", "dumpsys", "package", "com.absinthe.libchecker.debug"], text=True
    )
    version = re.search(r"^\s*versionName=(.+)$", package, re.MULTILINE)
    code = re.search(r"^\s*versionCode=(\d+)", package, re.MULTILINE)
    if not version or not code or re.search(r"^\s*flags=\[.*DEBUGGABLE", package, re.MULTILINE):
        raise ValueError("Install the non-debuggable FOSS benchmark target first")
    current = collect(serial, run, set())
    metadata = {"versionName": version[1].strip(), "versionCode": int(code[1])}
    if previous:
        baseline_path = previous[-1]
        metadata["baseline"] = baseline_path.parent.name
        baseline = json.loads(baseline_path.read_text())
        print(f"Baseline: {baseline_path}")
        write_comparison(run / "comparison.md", baseline, current)
        if retry_percent is not None:
            methods = slower_methods(baseline, current, retry_percent)
            if methods:
                retry = collect(serial, run / "retry", methods)
                selected = dict(baseline)
                selected["benchmarks"] = [
                    case for case in baseline["benchmarks"]
                    if f'{case["className"]}#{case["name"]}' in methods
                ]
                write_comparison(run / "retry" / "comparison.md", selected, retry)
    (run / "target.json").write_text(json.dumps(metadata, indent=2) + "\n")
    # Only complete, comparable runs can become the next baseline.
    (run / "benchmark.json").rename(run / "complete.json")
    print(f"Recorded {len(current['benchmarks'])} benchmarks in {run}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("serial")
    parser.add_argument("history", type=Path)
    parser.add_argument("--retry-percent", type=float, help="Repeat slower scenarios once above this percentage")
    args = parser.parse_args()
    if not re.fullmatch(r"[\w.:-]+", args.serial) or args.serial in (".", ".."):
        parser.error("Invalid device serial")
    if args.retry_percent is not None and not 0 < args.retry_percent < float("inf"):
        parser.error("--retry-percent must be positive and finite")
    try:
        record(args.serial, args.history, args.retry_percent)
    except (OSError, KeyError, TypeError, ValueError, subprocess.CalledProcessError) as error:
        parser.error(str(error))
