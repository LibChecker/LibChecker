"""Summarize the last 30 attempts for this Android API and shard."""

from collections import defaultdict
import json
import math
import os
from statistics import median
import xml.etree.ElementTree as ET


def summarize(history):
    cases = defaultdict(list)
    for run in history:
        for name, sample in run["cases"].items():
            cases[name].append(sample)
    rows = []
    for name, samples in cases.items():
        times = sorted(seconds for seconds, _ in samples)
        failures = sum(bool(failed) for _, failed in samples)
        timeouts = sum(failed == "timeout" for _, failed in samples)
        rows.append({
            "case": name, "runs": len(times), "failures": failures, "timeouts": timeouts,
            "failure_rate": failures / len(times), "p50": median(times),
            "p95": times[math.ceil(0.95 * len(times)) - 1], "max": times[-1],
        })
    return sorted(rows, key=lambda row: (-row["failure_rate"], -row["p95"], row["case"]))


def record(directory, cache, run_id, timeout=None):
    cases = {}
    if timeout:
        # A stalled attempt can end before UTP writes any XML. Never synthesize
        # a JUnit result or attribute an offline device to the active test.
        if timeout["state"] != "device":
            return
        cases[timeout["case"]] = [timeout["elapsed"], "timeout"]
    else:
        for report in directory.rglob("TEST-*.xml"):
            for case in ET.parse(report).iter("testcase"):
                if case.find("skipped") is not None:
                    continue
                name = f"{case.get('classname')}#{case.get('name')}"
                failed = case.find("failure") is not None or case.find("error") is not None
                cases[name] = [float(case.get("time", "0")), failed]
    if not cases:
        return
    current = {"id": run_id, "revision": os.getenv("GITHUB_SHA"), "cases": cases}
    try:
        previous = json.loads(cache.read_text()) if cache.is_file() else []
        history = [run for run in previous if run["id"] != run_id][-29:] + [current]
        rows = summarize(history)
    except (ValueError, TypeError, KeyError, AttributeError, IndexError):
        print("Ignoring invalid Android timing cache.")
        history = [current]
        rows = summarize(history)
    cache.parent.mkdir(parents=True, exist_ok=True)
    cache.write_text(json.dumps(history, separators=(",", ":")))
    directory.mkdir(parents=True, exist_ok=True)
    (directory / "case-statistics.json").write_text(json.dumps(rows, indent=2))
    print(f"\n### Android timing history ({len(history)} attempts, seconds)\n")
    print("Highest failure rate, then slowest P95. Timeouts use elapsed time at termination. Skips and missing cases are excluded.\n")
    print("| Case | Failures | Timeouts | Rate | P50 | P95 | Max |\n|---|---:|---:|---:|---:|---:|---:|")
    for row in rows[:12]:
        name = row["case"].removeprefix("com.absinthe.libchecker.").replace("|", "&#124;")
        print(f"| `{name}` | {row['failures']}/{row['runs']} | {row['timeouts']} | {row['failure_rate']:.1%} "
              f"| {row['p50']:.2f} | {row['p95']:.2f} | {row['max']:.2f} |")
