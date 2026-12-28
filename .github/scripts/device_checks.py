"""Run the newer core suite on one explicitly selected phone, preserving its debug install."""

import argparse
import os
import re
import shlex
import subprocess
import time

from core_android_tests import ROOT, expected_cases, selectors
from managed_checks import APIS


def verify_output(output, api):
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
                    passed.add(case)
                else:
                    failures.append(f"{case} (status {code})")
            fields = {}
    found = passed | {case.partition("#")[0] for case in passed}
    missing = expected_cases(api) - found
    complete = re.search(rf"^OK \({len(passed)} tests?\)$", output, re.M)
    if failures or missing or not complete or not output.rstrip().endswith("INSTRUMENTATION_CODE: -1"):
        raise SystemExit(f"API {api}: {len(passed)} passed, failures/skips: {failures}, missing: {sorted(missing)}")
    print(f"API {api}: {len(passed)} core tests passed")


def run(serial):
    def adb(*args):
        return subprocess.check_output(["adb", "-s", serial, *args], text=True)

    api = int(adb("shell", "getprop", "ro.build.version.sdk"))
    if api < max(APIS) or adb("shell", "getprop", "ro.kernel.qemu").strip() == "1":
        raise SystemExit(f"Select a physical device running API {max(APIS)} or newer")
    print(f"API {api}, page size {adb('shell', 'getconf', 'PAGE_SIZE').strip()} bytes", flush=True)
    wrapper = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
    subprocess.run([str(wrapper), ":app:assembleFossDebug", ":app:assembleFossDebugAndroidTest"], cwd=ROOT, check=True)
    for variant in ("foss/debug", "androidTest/foss/debug"):
        apk, = (ROOT / "app/build/outputs/apk" / variant).glob("*.apk")
        adb("install", "-r", "-t", str(apk))
    report = ROOT / "app/build/reports/device-core" / f"api{api}-{time.time_ns()}.txt"
    report.parent.mkdir(parents=True, exist_ok=True)
    print(f"Running core tests, report: {report}", flush=True)
    started = time.monotonic()
    # The full filter exceeds adb's shell service request limit. Send the command
    # on stdin, without staging a selector file on the development phone.
    command = shlex.join([
        "am", "instrument", "-w", "-r", "-e", "offline", "true", "-e", "developmentPhone", "true",
        "-e", "class", ",".join(selectors(api)),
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
    verify_output(output, api)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    run(parser.parse_args().serial)
