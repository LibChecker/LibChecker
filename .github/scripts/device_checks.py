"""Run the newer core suite on one explicitly selected phone, preserving its debug install."""

import argparse
import os
import re
import shlex
import subprocess
import sys
import time

from core_android_tests import ROOT, expected_cases, selectors
from managed_checks import APIS


PROFILES = {
    "full": "full",
    "smoke": "smoke",
    "integration": "smoke,home,app-list,detail,archive,reference,snapshot,rules,monitor,settings,app-functions",
}


def verify_output(output, api, profile="full"):
    passed = set()
    failures = []
    fields = {}
    for line in output.splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key, _, value = line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            fields[key] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code = line.split()[-1]
            # Instrumentation.sendStatus also emits stream-only measurement messages.
            if code == "0" and set(fields) == {"stream"}:
                fields = {}
                continue
            if code != "1":
                name = fields.get("class", "")
                case = f"{name}#{fields.get('test', '')}"
                if code == "0" and name and fields.get("test"):
                    if case in passed:
                        failures.append(f"duplicate {case}")
                    passed.add(case)
                else:
                    failures.append(f"{case} (status {code})")
            fields = {}
    found = passed | {case.partition("#")[0] for case in passed}
    expected = expected_cases(api, profile=PROFILES[profile], exact=True)
    missing = expected - found
    failures.extend(f"unexpected {name}" for name in sorted(passed - expected))
    complete = re.search(rf"^OK \({len(passed)} tests?\)$", output, re.M)
    if failures or missing or not complete or not output.rstrip().endswith("INSTRUMENTATION_CODE: -1"):
        raise SystemExit(f"API {api}: {len(passed)} passed, failures/skips: {failures}, missing: {sorted(missing)}")
    print(f"API {api}: {len(passed)} core tests passed")


def performance(serial, scenario, workload, *, measure=False, allow_media=False):
    if not scenario or scenario == "zip" or scenario.startswith("zip.") or not (workload or "").strip():
        raise SystemExit("Choose an Android scenario and matching --workload; see performance/perf.py list")
    if allow_media and not measure:
        raise SystemExit("Media permission is only applicable to measurements")
    cmd = [sys.executable, str(ROOT / "performance/perf.py"), "run" if measure else "baseline",
           scenario, "--serial", serial, "--workload", workload]
    if allow_media:
        cmd.append("--allow-jetpack-media")
    # perf.py owns environment matching, the debuggable/benchmark variant check and media opt-in.
    return subprocess.run(cmd, cwd=ROOT).returncode


def run(serial, profile="full", *, scenario=None, workload=None, measure=False, allow_media=False, preview=False):
    def adb(*args):
        return subprocess.check_output(["adb", "-s", serial, *args], text=True)

    api = int(adb("shell", "getprop", "ro.build.version.sdk"))
    minimum = max(APIS) if profile == "full" else min(APIS)
    if api < minimum or serial.startswith("emulator-") or adb("shell", "getprop", "ro.kernel.qemu").strip() == "1":
        raise SystemExit(f"Select a physical device running API {minimum} or newer")
    print(f"API {api}, page size {adb('shell', 'getconf', 'PAGE_SIZE').strip()} bytes", flush=True)
    if profile == "performance":
        if preview:
            raise SystemExit("Omit --measure to query the matching baseline without collecting")
        return performance(serial, scenario, workload, measure=measure, allow_media=allow_media)
    if scenario or workload or measure or allow_media:
        raise SystemExit("Performance options require --profile performance")
    selection = PROFILES[profile]
    names = selectors(api, profile=selection)
    if not names or any("DatabaseRestoreJourneyTest" in name for name in names):
        raise SystemExit("Unsafe or empty phone selection")
    required = expected_cases(api, profile=selection, exact=True)
    print(f"{profile}: {sum('#' in case for case in required)} expected cases")
    if preview:
        print("\n".join(names))
        return
    wrapper = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
    subprocess.run([str(wrapper), ":app:assembleFossDebug", ":app:assembleFossDebugAndroidTest"], cwd=ROOT, check=True)
    for variant in ("foss/debug", "androidTest/foss/debug"):
        apk, = (ROOT / "app/build/outputs/apk" / variant).glob("*.apk")
        adb("install", "-r", "-t", str(apk))
    report = ROOT / "app/build/reports/device-core" / f"api{api}-{profile}-{time.time_ns()}.txt"
    report.parent.mkdir(parents=True, exist_ok=True)
    print(f"Running core tests, report: {report}", flush=True)
    started = time.monotonic()
    # The full filter exceeds adb's shell service request limit. Send the command
    # on stdin, without staging a selector file on the development phone.
    command = shlex.join([
        "am", "instrument", "-w", "-r", "-e", "offline", "true", "-e", "developmentPhone", "true",
        "-e", "class", ",".join(names),
        "com.absinthe.libchecker.debug.test/com.absinthe.libchecker.CoreTestRunner",
    ])
    # Keep am (and therefore UiAutomation) alive across USB reconnects.
    remote = f"/data/local/tmp/lc-core-{time.time_ns()}.txt"
    script = (
        f"setsid sh -c {shlex.quote(command + '; echo LC_EXIT=$?')} "
        f">{remote} 2>&1 </dev/null & child=$!; sleep 1; kill -0 $child || test -s {remote}"
    )
    subprocess.run(["adb", "-s", serial, "shell", "sh"], input=(script + "\n").encode(), check=True)
    while time.monotonic() - started < 45 * 60:
        result = subprocess.run(["adb", "-s", serial, "shell", "tail", "-n", "1", remote],
                                capture_output=True, text=True, timeout=15)
        if result.returncode == 0 and result.stdout.startswith("LC_EXIT="):
            break
        time.sleep(2)
    else:
        raise SystemExit(f"Device test timed out. Inspect {remote} on the selected phone")
    subprocess.run(["adb", "-s", serial, "pull", remote, str(report)], check=True)
    adb("shell", "rm", remote)
    output, _, status = report.read_text(encoding="utf-8").rpartition("LC_EXIT=")
    if status.strip() != "0":
        raise SystemExit(f"Instrumentation command failed. Inspect {report}")
    print(f"Device suite took {time.monotonic() - started:.1f}s")
    if profile == "full":
        verify_output(output, api)
    else:
        verify_output(output, api, profile)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--profile", choices=(*PROFILES, "performance"), default="full")
    parser.add_argument("--preview", action="store_true", help="Read device capabilities and print selection; no install")
    parser.add_argument("--scenario")
    parser.add_argument("--workload")
    parser.add_argument("--measure", action="store_true", help="Collect instead of looking up a baseline")
    parser.add_argument("--allow-jetpack-media", dest="allow_media", action="store_true",
                        help="Only after explicit authorization for Jetpack media output")
    raise SystemExit(run(**vars(parser.parse_args())))
