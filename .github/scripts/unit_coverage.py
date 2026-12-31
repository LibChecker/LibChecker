"""Summarize FOSS JVM coverage, including executable lines touched by a PR."""

from collections import defaultdict
from pathlib import Path
import re
import subprocess
import sys
import xml.etree.ElementTree as ET


def changed_lines(diff):
    changed = defaultdict(set)
    path = None
    for line in diff.splitlines():
        if line.startswith("diff --git "):
            path = None
        elif line.startswith(("+++ b/app/src/", "+++ b/shared/src/")):
            parts = line[6:].split("/", 4)
            sources = ("commonMain", "jvmMain") if parts[0] == "shared" else ("main", "foss")
            if len(parts) == 5 and parts[2] in sources and parts[3] in ("java", "kotlin"):
                path = parts[4]
        elif path and line.startswith("@@ "):
            match = re.search(r"\+(\d+)(?:,(\d+))? @@", line)
            start = int(match[1])
            count = int(match[2] or 1)
            if count:
                changed[path].update(range(start, start + count))
    return changed


def rate(covered, total):
    return f"{covered}/{total} ({covered / total:.1%})" if total else "—"


def summarize_sources(coverage, changed):
    groups = defaultdict(lambda: [0, 0, 0, 0])
    missing = set(changed)
    for package in coverage.findall("package"):
        name = package.get("name")
        area = "/".join(name.removeprefix("com/absinthe/libchecker/").split("/")[:2])
        for source in package.findall("sourcefile"):
            path = name + "/" + source.get("name")
            missing.discard(path)
            for line in source.findall("line"):
                targets = [area]
                if int(line.get("nr")) in changed.get(path, ()):
                    targets.append("Changed lines")
                for target in targets:
                    counts = groups[target]
                    counts[0] += int(line.get("ci")) > 0
                    counts[1] += 1
                    counts[2] += int(line.get("cb", 0))
                    counts[3] += int(line.get("cb", 0)) + int(line.get("mb", 0))
    print("\n| Source area | Lines | Branches |\n|---|---:|---:|")
    if changed:
        groups.setdefault("Changed lines", [0, 0, 0, 0])
    for name, (covered, total, branches, branch_total) in sorted(groups.items()):
        print(f"| {name} | {rate(covered, total)} | {rate(branches, branch_total)} |")
    if missing:
        print(f"\n{len(missing)} changed source files had no matching coverage entry.")


def require_architecture_tests(suites):
    expected = {
        "architecture.ArchitectureTest": {
            "productionBoundaries",
            "sharedEnginesKeepPlatformAdaptersOutsideTheirModelsAndAlgorithms",
            "rejectsDataAndUiDependenciesInUseCases",
            "detectsPersistenceInsideLambda",
            "rejectsJavaViewField",
            "distinguishesRetiredPackagesAndDaoAccessFromEntityBinding",
            "rejectsDomainDatabaseDependencies",
            "rejectsInfrastructureAndCrossSliceUiDependencies",
            "detectsRoomBackupAccessFromController",
            "rejectsBackupEngineLifecycleDependencies",
            "rejectsIoDispatcherInUi",
        },
        "data.rules.RuleBundleStoreTest": {"publishedBundleOwnsExactlyOneDatabaseAndMetadata"},
    }
    for name, methods in expected.items():
        executed = {
            case.get("name")
            for suite in suites
            for case in suite.findall("testcase")
            if case.get("classname") == "com.absinthe.libchecker." + name and case.find("skipped") is None
        }
        missing = methods - executed
        if missing:
            raise SystemExit(f"Missing or skipped architecture checks in {name}: {sorted(missing)}")


def main(base):
    suites = []
    for directory in ("app/build/test-results/testFossDebugUnitTest", "shared/build/test-results/jvmTest"):
        reports = list(Path(directory).glob("TEST-*.xml"))
        if not reports:
            raise SystemExit(f"Missing JVM test results in {directory}")
        suites.extend(ET.parse(path).getroot() for path in reports)
    total, failures, errors, skipped = (
        sum(int(suite.get(key, 0)) for suite in suites)
        for key in ("tests", "failures", "errors", "skipped")
    )
    failed = failures + errors
    print(f"### FOSS JVM tests\n\n{total - failed - skipped} passed, {failed} failed, {skipped} skipped")
    if total == skipped:
        raise SystemExit("No JVM tests executed")
    if failed:
        raise SystemExit("JVM tests failed")
    require_architecture_tests(suites)
    reports = [
        ET.parse("app/build/reports/coverage/test/foss/debug/report.xml"),
        ET.parse("shared/build/reports/jacoco/test/jacocoTestReport.xml"),
    ]
    print("\n| Coverage | Covered | Total | Rate |\n|---|---:|---:|---:|")
    for kind in ("LINE", "BRANCH", "METHOD", "CLASS"):
        counters = [report.find(f"counter[@type='{kind}']") for report in reports]
        if None in counters:
            raise SystemExit(f"Missing {kind} coverage")
        covered = sum(int(counter.attrib["covered"]) for counter in counters)
        total = covered + sum(int(counter.attrib["missed"]) for counter in counters)
        if not total:
            raise SystemExit(f"Empty {kind} coverage")
        print(f"| {kind.title()} | {covered} | {total} | {covered / total:.2%} |")
    # Include both sides of source-set moves so unchanged code is not counted as new.
    diff = subprocess.check_output(
        ["git", "diff", "--find-renames", "--unified=0", "--no-color", base, "--", "app/src/main", "app/src/foss", "shared/src"],
        encoding="utf-8",
    ) if base else ""
    coverage = ET.Element("report")
    for report in reports:
        coverage.extend(report.findall("package"))
    summarize_sources(coverage, changed_lines(diff))


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "")
