"""Compare two Jetpack Macrobenchmark JSON reports from the same device build."""

import argparse
import json
import math
from pathlib import Path


def measurements(report):
    result = {}
    for case in report["benchmarks"]:
        params = json.dumps(case.get("params", {}), sort_keys=True)
        scenario = (case["className"], case["name"], params)
        overruns = case.get("sampledMetrics", {}).get("frameOverrunMs", {}).get("runs", [])
        frames = [frame for run in overruns for frame in run]
        if frames:
            if not all(math.isfinite(frame) for frame in frames):
                raise ValueError(f"Invalid frame duration: {scenario}")
            key = (*scenario, "framesOverBudget", "percent")
            if key in result:
                raise ValueError(f"Duplicate measurement: {key}")
            result[key] = 100 * sum(frame > 0 for frame in frames) / len(frames)
        for group, statistics in (("metrics", ("median",)), ("sampledMetrics", ("P50", "P95", "P99"))):
            for metric, values in case.get(group, {}).items():
                for statistic in statistics:
                    if statistic not in values:
                        continue
                    value = values[statistic]
                    key = (*scenario, metric, statistic)
                    if key in result or not math.isfinite(value):
                        raise ValueError(f"Duplicate or invalid measurement: {key}")
                    result[key] = value
    if not result:
        raise ValueError("No benchmark measurements")
    return result


def check_environment(before, after):
    builds = [report["context"]["build"] for report in (before, after)]
    for key in ("model", "fingerprint"):
        if not builds[0].get(key) or builds[0][key] != builds[1].get(key):
            raise ValueError(f"Missing or different device {key}")
    for key in ("compilationMode", "artMainlineVersion"):
        if before["context"].get(key) != after["context"].get(key):
            raise ValueError(f"Different benchmark environment: {key}")


def compare(before, after):
    check_environment(before, after)
    baseline = measurements(before)
    current = measurements(after)
    missing = baseline.keys() - current.keys()
    if missing:
        raise ValueError(f"Missing measurements: {sorted(missing)}")
    print("| Scenario | Metric | Baseline | Current | Change |")
    print("|---|---|---:|---:|---:|")
    for key, old in sorted(baseline.items()):
        owner, name, params, metric, statistic = key
        new = current[key]
        change = f"{(new - old) / abs(old):+.1%}" if old else f"{new - old:+.3f} absolute"
        scenario = f"{owner.split('.')[-1]}.{name}"
        if params != "{}":
            scenario += " " + params.replace("|", "&#124;")
        print(f"| {scenario} | {metric} {statistic} | {old:.3f} | {new:.3f} | {change} |")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("baseline", type=Path)
    parser.add_argument("current", type=Path)
    args = parser.parse_args()
    try:
        compare(json.loads(args.baseline.read_text()), json.loads(args.current.read_text()))
    except (OSError, KeyError, TypeError, ValueError) as error:
        parser.error(str(error))
