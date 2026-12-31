"""Exercise in-process database restore on a disposable emulator with a fresh FOSS debug install."""

import argparse
from contextlib import contextmanager
import os
from pathlib import Path
import re
import subprocess
import sys
import time

from android_history import classify, event


@contextmanager
def stage(serial, name):
    started = time.monotonic()
    print(f"[{serial}] START {name}", flush=True)
    try:
        yield
    except BaseException as error:
        if name == "Check clean emulator" or name.startswith("Install "):
            event("restore-setup", classify(str(error)), time.monotonic() - started)
        print(f"[{serial}] FAILED {name} after {time.monotonic() - started:.1f}s", flush=True)
        raise
    print(f"[{serial}] DONE {name} in {time.monotonic() - started:.1f}s", flush=True)


def heap_status(result):
    match = re.search(r"^INSTRUMENTATION_RESULT: heapBytes=(\d+)\s*$", result, re.M)
    if not match or not result.rstrip().endswith("INSTRUMENTATION_CODE: -1"):
        raise RuntimeError(f"Missing or failed heap probe: {result}")
    heap = int(match[1])
    print(f"API 29 app max heap: {heap} bytes", flush=True)
    if heap == 16 * 1024 * 1024:
        event("heap-preflight", "EMULATOR_BOOT", 0, signal=True)
        return 16
    return 0


def verify(serial, *, heap_only=False):
    def adb(*args, timeout=120):
        return subprocess.check_output(["adb", "-s", serial, *args], text=True, timeout=timeout)

    package = "com.absinthe.libchecker.debug"
    with stage(serial, "Check clean emulator"):
        if not re.fullmatch(r"emulator-\d+", serial) or adb("shell", "getprop", "ro.kernel.qemu").strip() != "1":
            raise ValueError("Use a disposable Android emulator")
        if adb("shell", "pm", "list", "packages", "-u", package).strip():
            raise ValueError("Use a fresh emulator without existing LibChecker debug data")
    root = Path(__file__).resolve().parents[2] / "app/build/outputs/apk"
    for variant in ("foss/debug", "androidTest/foss/debug"):
        with stage(serial, f"Install {variant}"):
            apk, = (root / variant).glob("*.apk")
            adb("install", "--no-streaming", "-t", str(apk))

    runner = f"{package}.test/com.absinthe.libchecker.CoreTestRunner"
    if heap_only:
        with stage(serial, "Probe process heap"):
            return heap_status(adb("shell", "am", "instrument", "-w", "-r", "-e", "probeHeap", "true", runner))

    def run(selector, *arguments, timeout=120):
        with stage(serial, f"{selector} (limit {timeout}s)"):
            result = adb(
                "shell", "am", "instrument", "-w", "-r", "-e", "freshEmulatorRestore", "true", "-e", "offline", "true",
                *arguments,
                "-e", "class", f"com.absinthe.libchecker.{selector}", runner,
                timeout=timeout,
            )
            if not completed(result, selector):
                raise RuntimeError(f"Unverified instrumentation result for {selector}: {result}")

    api = int(adb("shell", "getprop", "ro.build.version.sdk"))
    run_journey(serial, api, run)


def completed(result, selector):
    owner, method = selector.split("#")
    completed_cases = []
    fields = {}
    for line in result.splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key, _, value = line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            fields[key] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code = line.split()[-1]
            if code == "0" and "class" in fields:
                completed_cases.append((fields["class"], fields.get("test")))
            elif code != "1" and not (code == "0" and set(fields) == {"stream"}):
                return False
            fields = {}
    return (completed_cases == [("com.absinthe.libchecker." + owner, method)] and
            "OK (1 test)" in result and result.rstrip().endswith("INSTRUMENTATION_CODE: -1"))


def fresh_install(run):
    # Allow five minutes for an advancing cold scan, three one-minute UI waits and runner overhead.
    run("domain.home.HomeSearchJourneyTest#searchOpensMatchingDetailAndBackRestoresResult", timeout=540)
    run("domain.app.detail.ui.AppDetailIntentInstrumentedTest#permissionMenuOpensScannedReferenceAndReturnsToFilteredSource")


def rules_integration(run):
    analyze = "utils.extensions.ComposeResourcesApkSetTest#openingApksShowsSplitLibraryAndMatchedRule"
    run(analyze)
    run("data.rules.InstalledRulesBundleTest#updatedBundleChangesLookupAndRejectedReplacementKeepsItReadable",
        "-e", "activateFixtureRules", "true")
    run(analyze, "-e", "expectedFlutterLabel", "Updated\\ Flutter")
    print("Updated rule visible after reopening the split APK")


def database_restore(run):
    suite = "database.backup.DatabaseRestoreJourneyTest"
    run(f"{suite}#restoreWithLiveObservers", timeout=180)
    run(f"{suite}#verifyPersistedDatabase")
    print("Restored database verified in the running process and on cold open")


def run_journey(serial, api, run):
    phases = [("fresh-install", fresh_install)]
    if api >= 31:
        phases.append(("rules-integration", rules_integration))
    phases.append(("database-restore", database_restore))
    for name, action in phases:
        started = time.monotonic()
        try:
            with stage(serial, name):
                action(run)
        except Exception as error:
            event(name, classify(str(error)), time.monotonic() - started)
            raise
        event(name, "PASS", time.monotonic() - started)


class BootFailure(RuntimeError):
    pass


def verify_managed(api, *, heap_only=False):
    try:
        return run_copy(api, heap_only=heap_only)
    except BootFailure as error:
        print(f"{error}. Starting one fresh emulator copy.", flush=True)
        return run_copy(api, heap_only=heap_only)


def managed_image(avds, api):
    images = list(avds.glob(f"dev{api}_*.ini"))
    if len(images) > 1 and api == "29":
        # Both images can be installed when reproducing the Linux CI shard locally.
        # Follow coreApi29.require64Bit instead of taking the first directory entry.
        abi = "x86_64" if os.environ.get("GITHUB_ACTIONS") == "true" else "x86"
        images = [image for image in images if image.stem == f"dev29_google_apis_{abi}_Pixel_2"]
    if len(images) != 1:
        raise RuntimeError(f"Expected one matching API {api} managed device in {avds}, found {len(images)}")
    return images[0]


def boot_ready(serial, api):
    command = "getprop sys.boot_completed"
    expected = ["1"]
    if api == "37":
        command += "; service check phone"
        expected.append("Service phone: found")
    result = subprocess.run(
        ["adb", "-s", serial, "shell", command], capture_output=True, text=True, timeout=15,
    )
    return result.returncode == 0 and result.stdout.strip().splitlines() == expected


def run_copy(api, *, heap_only):
    home = Path(os.environ.get("ANDROID_USER_HOME", Path.home() / ".android"))
    avds = Path(os.environ.get("ANDROID_AVD_HOME", home / "avd/gradle-managed"))
    image = managed_image(avds, api)
    emulator = Path(os.environ["ANDROID_HOME"]) / "emulator/emulator"
    # adb can briefly retain a stopped probe. Never use its serial for restore.
    port = "5584" if heap_only else {"29": "5580", "37": "5582"}[api]
    serial = f"emulator-{port}"
    if serial in subprocess.check_output(["adb", "devices"], text=True, timeout=15):
        raise RuntimeError(f"{serial} is already in use")
    # API 37 Quick Boot can resume a dying phone service, then crash system_server
    # on the first network callback. Cold boot only the disposable restore copy.
    # API 29 must keep using the same snapshot as its process-heap preflight.
    snapshot = "-no-snapshot" if api == "37" else "-no-snapshot-save"
    gpu = os.environ.get("GPU_MODE") or ("swiftshader_indirect" if os.environ.get("GITHUB_ACTIONS") else "auto")
    process = subprocess.Popen(
        [emulator, "-avd", image.stem, "-read-only", snapshot, "-no-window",
         "-no-audio", "-gpu", gpu, "-port", port],
        env={**os.environ, "ANDROID_AVD_HOME": str(avds)},
    )
    try:
        with stage(serial, f"Boot {image.stem}"):
            deadline = time.monotonic() + 180
            while time.monotonic() < deadline and process.poll() is None:
                try:
                    if boot_ready(serial, api):
                        break
                except subprocess.TimeoutExpired:
                    continue
                time.sleep(2)
            else:
                event("restore-boot", "EMULATOR_BOOT", time.monotonic() - (deadline - 180))
                raise BootFailure(f"Failed to boot {image.stem}")
        if api == "37":
            image_info = subprocess.check_output(
                ["adb", "-s", serial, "shell", "getprop ro.build.version.sdk; getconf PAGE_SIZE"],
                text=True, timeout=15,
            ).split()
            if image_info != ["37", "16384"]:
                raise RuntimeError(f"Expected API 37 with 16 KB pages, got {image_info}")
            print(f"[{serial}] API 37, 16 KB pages, phone service registered", flush=True)
        return verify(serial, heap_only=heap_only)
    except Exception:
        if os.environ.get("GITHUB_JOB") == "android-core":
            from android_watchdog import ARTIFACTS, diagnose

            diagnose(serial, ARTIFACTS / f"restore-{serial}-{time.time_ns()}")
        # Capture failures before the disposable emulator and its crash buffers disappear.
        try:
            logs = subprocess.check_output(
                ["adb", "-s", serial, "logcat", "-d", "-b", "crash", "-b", "system",
                 "-b", "events", "-b", "main", "AndroidRuntime:E", "DEBUG:F", "ActivityManager:I",
                 "am_anr:I", "am_crash:I", "am_kill:I", "TestRunner:I", "*:S"],
                text=True, errors="replace", timeout=15,
            )
            print("\n".join(logs.splitlines()[-300:]))
            # On a bad API 29 snapshot system_server can die during installation,
            # before the app has a chance to report Runtime.maxMemory().
            if heap_only and api == "29" and re.search(
                r"\bam_crash\s*:\s*\[\d+,\d+,system_server,-?\d+,java\.lang\.OutOfMemoryError,"
                r".*\bgrowth limit 16777216\b", logs
            ):
                event("heap-preflight", "EMULATOR_BOOT", 0, signal=True)
                print("API 29 system_server hit the 16 MiB fallback heap", flush=True)
                return 16
        except (OSError, subprocess.SubprocessError) as error:
            print(f"Could not collect emulator logs: {error}")
        raise
    finally:
        with stage(serial, "Stop emulator"):
            # On Windows terminate() kills the launcher, leaving QEMU on the
            # probe port. Address only the disposable AVD we just started.
            if sys.platform == "win32" and process.poll() is None:
                try:
                    console = ["adb", "-s", serial, "emu"]
                    name = subprocess.run([*console, "avd", "name"], capture_output=True, text=True, timeout=10)
                    if name.returncode == 0 and name.stdout.splitlines()[:1] == [image.stem]:
                        subprocess.run([*console, "kill"], check=True, timeout=10)
                except (OSError, subprocess.SubprocessError) as error:
                    print(f"Could not stop emulator through its console: {error}")
            process.terminate()
            process.wait(timeout=30)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    device = parser.add_mutually_exclusive_group(required=True)
    device.add_argument("--serial")
    device.add_argument("--managed", choices=("29", "37"))
    device.add_argument("--check-api29-heap", action="store_true")
    args = parser.parse_args()
    if args.check_api29_heap:
        raise SystemExit(verify_managed("29", heap_only=True))
    if args.managed:
        verify_managed(args.managed)
    else:
        verify(args.serial)
