"""Summarize the last 30 attempts for this Android API and shard."""

from collections import Counter, defaultdict
from datetime import datetime, timezone
import json
import math
import os
from pathlib import Path
import re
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
                if case.find("skipped") is not None or case.get("classname") == "android-test":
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


# Only fixed categories, phase names and counts leave the job. Do not persist
# assertion text, package inventories, device identifiers or logcat lines.
def classify(message, log=""):
    target = r"com\.absinthe\.libchecker\.debug\b"
    render = re.search(rf"RenderThread\s+>>>\s*{target}", log)
    if render and re.search(r"signal [0-9]+ \(SIG|Fatal signal", log) and re.search(
            r"EGL_BAD_CONTEXT|F OpenGLRenderer|libhwui\.so", log):
        return "RENDER_CRASH"
    if "Process crashed" in message or ("FATAL EXCEPTION" in log and re.search(rf"Process: {target}", log)):
        return "APP_CRASH"
    if re.search(r"device offline|device .* not found", message, re.I):
        return "DEVICE_OFFLINE"
    if re.search(r"AssertionError: .* after \d+ms \(.*(?:resumed=|main.thread|no main-thread)", message):
        return "UI_TIMEOUT"
    if re.search(r"FixtureException|(?:invalid|missing|malformed) (?:test )?fixture\b|fixture setup failed", message, re.I):
        return "FIXTURE"
    if "AssertionError" in message or "ComparisonFailure" in message:
        return "ASSERTION"
    return "UNKNOWN"


def event(phase, category, elapsed, *, signal=False):
    if os.getenv("GITHUB_JOB") != "android-core" or not os.getenv("RUNNER_TEMP"):
        return
    try:
        with (Path(os.environ["RUNNER_TEMP"]) / "android-events.jsonl").open("a", encoding="utf-8") as stream:
            print(json.dumps({"stage": phase, "category": category, "signal": signal, "seconds": round(elapsed, 3)}), file=stream)
    except OSError:
        print("::warning::Unable to append Android diagnostics")


def inspect_reports(directory, marker, expected):
    reports = list(directory.rglob("TEST-*.xml"))
    if not marker.is_file() or not reports or any(p.stat().st_mtime_ns < marker.stat().st_mtime_ns for p in reports):
        return {"missing": len(expected), "skipped": 0, "categories": ["INCOMPLETE"]}
    seen = set()
    skipped = 0
    categories = []
    crash = False
    for report in reports:
        for case in ET.parse(report).iter("testcase"):
            owner, method = case.get("classname", ""), case.get("name", "")
            if owner == "android-test" and method == "testRunFailed":
                crash |= "Process crashed" in "".join(case.itertext())
                continue
            key = f"{owner}#{method}"
            if key in seen or key not in expected:
                categories.append("INCOMPLETE")
            seen.add(key)
            if case.find("skipped") is not None or case.get("classname") == "android-test":
                skipped += 1
            for err in case:
                if err.tag not in ("failure", "error"):
                    continue
                log = ""
                # Only the corresponding test's log can explain its failure.
                candidate = report.parent / f"logcat-{owner}-{method}.txt"
                if (key in expected and candidate.is_file() and
                        candidate.stat().st_mtime_ns >= marker.stat().st_mtime_ns):
                    log = candidate.read_text(errors="replace")
                categories.append(classify(err.get("message", "") + "\n" + (err.text or ""), log))
    missing = len(expected - seen)
    if crash and not {"RENDER_CRASH", "APP_CRASH"}.intersection(categories):
        if "UNKNOWN" in categories:
            categories.remove("UNKNOWN")
        categories.append("APP_CRASH")
    if (missing or skipped) and not categories:
        categories.append("INCOMPLETE")
    return {"missing": missing, "skipped": skipped, "categories": categories}


def attempt_summary(rows):
    first = [r for r in rows if r["attempt"] == 1]
    times = sorted(r["seconds"] for r in rows if r["seconds"] is not None)
    return {
        "attempts": len(rows), "first": len(first), "first_pass": sum(r["first_pass"] for r in first),
        "passed": sum(r["passed"] for r in rows), "timed": len(times),
        "p50": round(median(times), 2) if times else None,
        "p95": round(times[math.ceil(.95 * len(times)) - 1], 2) if times else None,
        "missing": sum(r["missing"] for r in rows), "skipped": sum(r["skipped"] for r in rows),
        "failures": dict(Counter((e["stage"] + ":" + e["category"]) for r in rows for e in r["issues"])),
    }


def append_attempt(path, current):
    try:
        history = json.loads(path.read_text()) if path.exists() else []
        history = [r for r in history if (r["run"], r["attempt"], r["context"]) !=
                   (current["run"], current["attempt"], current["context"])]
        attempt_summary(history)
    except (KeyError, ValueError, TypeError):
        print("::warning::Invalid attempt history; starting a new window")
        history = []
    history = history[-511:] + [current]
    path.parent.mkdir(exist_ok=True, parents=True)
    path.write_text(json.dumps(history, separators=(",", ":")))
    group = [r for r in history if r["context"] == current["context"]]
    return {"matching": attempt_summary(group),
            "revision": attempt_summary([r for r in group if r["revision"] == current["revision"]])}


def ci_summary(cache):
    from core_android_tests import ROOT, expected_cases

    env = os.environ
    api, shard, profile, suite = int(env["API"]), env["SHARD"], env["PROFILE"], env["SUITE"]
    directory = ROOT / f"app/build/outputs/androidTest-results/managedDevice/debug/flavors/foss/coreApi{api}"
    marker = ROOT / "app/build/reports/android-watchdog/tests-started"
    events = Path(env["RUNNER_TEMP"]) / "android-events.jsonl"
    stages = [json.loads(line) for line in events.read_text().splitlines()] if events.exists() else []
    issues = [e for e in stages if e["category"] not in ("PASS", "FAILED")]
    data = {"missing": 0, "skipped": 0, "categories": []}
    if suite != "restore":
        expected = {case for case in expected_cases(api, shard, profile, exact=True) if "#" in case}
        data = inspect_reports(directory, marker, expected)
        for reason in data["categories"]:
            if reason in ("INCOMPLETE", "UNKNOWN") and any(
                    e["category"] in ("WATCHDOG", "DEVICE_OFFLINE", "EMULATOR_BOOT") for e in issues):
                continue
            issues.append({"stage": "instrumentation", "category": reason})
    passed = env.get("COMPLETION") == "success" and not data["categories"]
    if not passed and not issues:
        failed = next((e["stage"] for e in stages if e["category"] == "FAILED"), "job")
        issues.append({"stage": failed, "category": "INCOMPLETE"})
    context = [api, profile, shard, suite, env.get("RUNNER_OS"), env.get("RUNNER_ARCH"),
               env.get("ImageOS"), env.get("GPU_MODE")]
    current = {
        "run": env["GITHUB_RUN_ID"], "attempt": int(env["GITHUB_RUN_ATTEMPT"]),
        "revision": env["GITHUB_SHA"], "context": context, "date": datetime.now(timezone.utc).isoformat(),
        "passed": passed, "first_pass": passed and not issues, "issues": issues, "stages": stages,
        "missing": data["missing"], "skipped": data["skipped"],
        "seconds": round(sum(e["seconds"] for e in stages if not e.get("signal")), 2) if stages else None,
    }
    summary = append_attempt(cache, current)
    report = cache.with_name("attempt-statistics.json")
    report.write_text(json.dumps({"current": current, **summary}, indent=2))
    print(f"\n### Android first attempts · API {api} / {suite} / {shard} / {profile}")
    print(f"Revision {current['revision'][:12]}; attempt {current['attempt']}; "
          f"missing {current['missing']}; skipped {current['skipped']}.")
    print("Environment:", " / ".join(str(v or "unknown") for v in context[4:]))
    print("Current evidence:", ", ".join(e["stage"] + ":" + e["category"] for e in issues) or "none")
    print("Times cover measured setup, instrumentation and restore stages, not the entire workflow.")
    for label, row in summary.items():
        rate = f"{row['first_pass'] / row['first']:.1%}" if row["first"] else "n/a"
        print(f"\n- {label}: first pass {rate} ({row['first_pass']}/{row['first']}); "
              f"{row['attempts']} attempts, {row['passed']} passed; "
              f"P50/P95 {row['p50']}/{row['p95']} s (n={row['timed']}); "
              f"missing {row['missing']}, skipped {row['skipped']}; {row['failures']}")


if __name__ == "__main__":
    import sys
    ci_summary(Path(sys.argv[1]))
