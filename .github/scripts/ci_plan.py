"""Conservative PR scheduling. Never derive coverage from observed results."""

import argparse
import json
import os
from pathlib import Path
import re
import subprocess

from android_test_profiles import DOMAINS
from core_android_tests import expected_cases


BENCHMARK = {
    f".github/scripts/{prefix}{module}.py"
    for module in ("compare_benchmarks", "record_benchmarks")
    for prefix in ("", "tests/test_")
}
APP = "app/src/main/kotlin/com/absinthe/libchecker/"
# Opt in reviewed boundaries only. Unknown implementations and all test infrastructure stay full.
UI = {
    "domain/home/ui/": "home app-list",
    "domain/app/list/ui/": "app-list home",
    "domain/app/detail/ui/": "detail archive reference",
    "domain/statistics/reference/ui/": "reference detail",
    "domain/statistics/chart/ui/": "reference",
    "domain/snapshot/detail/ui/": "snapshot detail",
    "domain/snapshot/list/ui/": "snapshot",
    "domain/snapshot/timenode/ui/": "snapshot",
    "domain/snapshot/track/ui/": "snapshot",
    "domain/settings/ui/": "settings rules monitor",
    "ui/home/": "home app-list",
    "ui/adapter/": "home app-list detail reference snapshot",
    "ui/preference/": "settings rules",
    "ui/navigation/": "home app-list detail archive reference snapshot settings rules monitor app-functions",
    "data/monitor/": "monitor",
    "services/Badge": "monitor",
    "services/Component": "monitor",
    "appfunctions/": "app-functions",
}
RISK = re.compile(r"apk|elf|dex|zip|manifest|native|evidence|cache|sync|database|room|restore|migration|schema|backup", re.I)
FULL_PR = [(29, "core"), (29, "detail"), (37, "core"), (37, "detail"), (37, "restore")]
FULL = [(api, suite) for api in (29, 37) for suite in ("core", "restore")]


def changed_paths(base, head, merge=None):
    def git(*args):
        return subprocess.check_output(["git", *args], timeout=90)

    if not all(re.fullmatch("[0-9a-f]{40}", sha) for sha in (base, head)):
        raise ValueError("missing revision")
    if merge and git("show", "-s", "--format=%P", merge).decode().split() != [base, head]:
        raise ValueError("unexpected merge parents")
    ancestor, = git("merge-base", "--all", base, head).decode().split()
    # With rename detection disabled, moves include both deleted and added paths.
    raw = git("diff", "--raw", "--no-abbrev", "-z", "--no-renames", "--no-ext-diff", ancestor, head, "--")
    if not raw or len(raw) > 180_000 or not raw.endswith(b"\0"):
        raise ValueError("empty or truncated diff")
    fields = raw[:-1].decode("utf-8").split("\0")
    if len(fields) % 2 or len(fields) > 2000:
        raise ValueError("invalid or oversized diff")
    paths = []
    for meta, path in zip(fields[::2], fields[1::2]):
        if not re.fullmatch(r":(?:100644|000000) (?:100644|000000) [a-f0-9]{40} [a-f0-9]{40} [AMD]", meta):
            raise ValueError("unexpected file type or mode")
        if not path or not path.isprintable() or "\\" in path or any(p in ("", ".", "..") for p in path.split("/")):
            raise ValueError("unsafe path")
        paths.append(path)
    return paths


def classify(path):
    if path in BENCHMARK:
        return "benchmark", set()
    if path in ("README.md", "LICENSE", "NOTICE") or (
        path.startswith(("docs/", "changelog/", "readme/")) and path.endswith(".md")
    ):
        return "docs", set()
    if re.fullmatch(r"app/src/main/res/(values|drawable|layout|menu)(?:-[\w-]+)?/[\w.]+\.xml", path):
        if RISK.search(path):
            return "full", set()
        return "resources", {"home", "app-list", "detail", "reference", "rules", "settings", "snapshot", "screenshot"}
    if path.startswith(APP) and path.endswith(".kt"):
        relative = path[len(APP):]
        if not RISK.search(relative):
            for prefix, group in UI.items():
                if relative.startswith(prefix):
                    return "android", set(group.split()) | {"screenshot"}
    return "full", set()


def schedule(event, profile):
    if profile == "full":
        rows = FULL_PR if event == "pull_request" else FULL
    elif event != "pull_request":
        raise ValueError("non-PR reduction")
    elif profile == "light":
        rows = []
    else:
        parts = profile.split(",")
        groups = set(parts[1:])
        if (parts[0] != "smoke" or not groups <= DOMAINS.keys() - {"backup"}
                or parts[1:] != sorted(groups) or "screenshot" not in groups):
            raise ValueError("invalid domain plan")
        rows = [(37, "core")]
        if "monitor" in groups:
            rows.append((29, "core"))
    return {"include": [{"api": api, "suite": suite} for api, suite in rows]}


def plan(event, paths, mode):
    domains = set()
    reasons = {}
    for path in paths:
        reason, groups = classify(path)
        reasons[path] = reason
        domains.update(groups)
    proposed = "full"
    if event == "pull_request" and paths and "full" not in reasons.values():
        proposed = "smoke," + ",".join(sorted(domains)) if domains else "light"
    profile = "full"
    if mode == "targeted" or (mode == "light" and proposed == "light"):
        profile = proposed
    return {"profile": profile, "proposed": proposed, "matrix": schedule(event, profile), "paths": reasons}


def jobs(event, profile):
    names = {"check"}
    if profile != "light":
        names.update(("unit", "android-core"))
        if event != "schedule":
            names.add("build")
    return names


def verify(event, needs):
    if set(needs) != {"plan", "check", "unit", "android-core", "build"} or needs["plan"]["result"] != "success":
        raise ValueError("missing or failed planning/dependency")
    output = needs["plan"]["outputs"]
    profile = output["profile"]
    matrix = schedule(event, profile)
    if json.loads(output["matrix"]) != matrix:
        raise ValueError("unexpected or incomplete matrix")
    planned = jobs(event, profile)
    for name in needs.keys() - {"plan"}:
        expected = "success" if name in planned else "skipped"
        if needs[name]["result"] != expected:
            raise ValueError(f"{name}: expected {expected}, got {needs[name]['result']}")
    # A successful matrix aggregate alone is not evidence that every row ran.
    for row in matrix["include"]:
        key = f"{row['suite']}{row['api']}"
        if needs["android-core"]["outputs"].get(key) != "ok":
            raise ValueError(f"no completion for {key}")
    if "build" in planned:
        for flavor in ("foss", "market"):
            if needs["build"]["outputs"].get(flavor) != "ok":
                raise ValueError(f"no completion for {flavor}")
    print(f"CI Required: {profile} passed")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", default=os.getenv("BASE_SHA"))
    parser.add_argument("--head", default=os.getenv("HEAD_SHA"))
    parser.add_argument("--mode", default=os.getenv("LC_PR_CI_MODE") or "targeted")
    parser.add_argument("--verify", action="store_true")
    parser.add_argument("--ci", action="store_true")
    args = parser.parse_args()
    event = os.environ["GITHUB_EVENT_NAME"] if args.ci else "pull_request"
    if args.verify:
        needs = json.loads(os.environ["NEEDS"])
        with Path(os.environ["GITHUB_STEP_SUMMARY"]).open("a") as out:
            print("### CI Required", file=out)
            for name in ("plan", "check", "unit", "android-core", "build"):
                job = needs.get(name, {})
                labels = sorted(key for key, value in (job.get("outputs") or {}).items() if value == "ok")
                print(f"- {name}: {job.get('result', 'missing')} {', '.join(labels)}", file=out)
        return verify(event, needs)
    paths = []
    reason = "non-PR: mandatory full verification"
    if event == "pull_request":
        try:
            paths = changed_paths(args.base or "", args.head or "", os.environ["GITHUB_SHA"] if args.ci else None)
            reason = f"{len(paths)} paths, {args.base}...{args.head}"
        except (OSError, subprocess.SubprocessError, ValueError) as exc:
            reason = f"cannot prove complete diff ({type(exc).__name__}): full"
    result = plan(event, paths, args.mode)
    profile = result["profile"]
    matrix = result["matrix"]
    summary = ["### CI plan", reason, f"Mode: {args.mode}; proposed: {result['proposed']}; running: {profile}",
               "Jobs: " + ", ".join(sorted(jobs(event, profile)))]
    for row in matrix["include"]:
        api, suite = row["api"], row["suite"]
        shard = suite if event == "pull_request" and profile == "full" else "all"
        restore = suite == "restore" or (api == 29 and shard == "detail")
        if suite != "restore":
            expected = {name for name in expected_cases(api, shard, profile, exact=True) if "#" in name}
            if not expected:
                raise ValueError("empty device selection")
            summary.append(f"- API {api} {shard}: {len(expected)} required cases")
        if restore:
            summary.append(f"- API {api} fresh restore + cold read")
    if args.mode in ("shadow", "light") and result["proposed"] != profile:
        proposal = result["proposed"]
        summary += ["", "Shadow only: " + ", ".join(sorted(jobs(event, proposal)))]
        for row in schedule(event, proposal)["include"]:
            api = row["api"]
            cases = expected_cases(api, profile=proposal)
            summary.append(f"- API {api}: {sum('#' in name for name in cases)} proposed cases")
    summary += ["", "Changed paths:", "~~~json", json.dumps(result["paths"], indent=2), "~~~"]
    report = "\n".join(summary)
    if args.ci:
        with Path(os.environ["GITHUB_OUTPUT"]).open("a") as out:
            print(f"profile={profile}", file=out)
            print("matrix=" + json.dumps(matrix, separators=(",", ":")), file=out)
        with Path(os.environ["GITHUB_STEP_SUMMARY"]).open("a") as out:
            print(report, file=out)
    else:
        print(report)


if __name__ == "__main__":
    main()
