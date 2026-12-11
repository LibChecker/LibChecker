"""Exercise in-process database restore on a disposable emulator with a fresh FOSS debug install."""

import argparse
import os
from pathlib import Path
import re
import subprocess
import time


def verify(serial):
    def adb(*args, timeout=120):
        return subprocess.check_output(["adb", "-s", serial, *args], text=True, timeout=timeout)

    package = "com.absinthe.libchecker.debug"
    if not re.fullmatch(r"emulator-\d+", serial) or adb("shell", "getprop", "ro.kernel.qemu").strip() != "1":
        raise ValueError("Use a disposable Android emulator")
    if adb("shell", "pm", "list", "packages", "-u", package).strip():
        raise ValueError("Use a fresh emulator without existing LibChecker debug data")
    root = Path(__file__).resolve().parents[2] / "app/build/outputs/apk"
    for variant in ("foss/debug", "androidTest/foss/debug"):
        apk, = (root / variant).glob("*.apk")
        adb("install", "--no-streaming", "-t", str(apk))

    def run(selector, *arguments, timeout=120):
        result = adb(
            "shell", "am", "instrument", "-w", "-r", "-e", "freshEmulatorRestore", "true",
            *arguments,
            "-e", "class", f"com.absinthe.libchecker.{selector}", f"{package}.test/androidx.test.runner.AndroidJUnitRunner",
            timeout=timeout,
        )
        if "OK (1 test)" not in result or "INSTRUMENTATION_STATUS_CODE: 0" not in result:
            raise RuntimeError(result)

    # Allow five minutes for an advancing cold scan, three one-minute UI waits and runner overhead.
    run("domain.home.HomeSearchJourneyTest#searchOpensMatchingDetailAndBackRestoresResult", timeout=540)
    run("domain.app.detail.ui.AppDetailIntentInstrumentedTest#permissionMenuOpensScannedReferenceAndReturnsToFilteredSource")
    if int(adb("shell", "getprop", "ro.build.version.sdk")) >= 31:
        analyze = "utils.extensions.ComposeResourcesApkSetTest#openingApksShowsSplitLibraryAndMatchedRule"
        run(analyze)
        run("data.rules.InstalledRulesBundleTest#updatedBundleChangesLookupAndRejectedReplacementKeepsItReadable",
            "-e", "activateFixtureRules", "true")
        run(analyze, "-e", "expectedFlutterLabel", "Updated\\ Flutter")
        print("Updated rule visible after reopening the split APK")
    suite = "database.backup.DatabaseRestoreJourneyTest"
    run(f"{suite}#restoreWithLiveObservers", timeout=180)
    run(f"{suite}#verifyPersistedDatabase")
    print("Restored database verified in the running process and on cold open")


def verify_managed(api):
    home = Path(os.environ.get("ANDROID_USER_HOME", Path.home() / ".android"))
    avds = Path(os.environ.get("ANDROID_AVD_HOME", home / "avd/gradle-managed"))
    image, = avds.glob(f"dev{api}_*.ini")
    emulator = Path(os.environ["ANDROID_HOME"]) / "emulator/emulator"
    serial = "emulator-5580"
    if serial in subprocess.check_output(["adb", "devices"], text=True):
        raise RuntimeError(f"{serial} is already in use")
    process = subprocess.Popen(
        [emulator, "-avd", image.stem, "-read-only", "-no-snapshot-save", "-no-window",
         "-no-audio", "-gpu", "swiftshader_indirect", "-port", "5580"],
        env={**os.environ, "ANDROID_AVD_HOME": str(avds)},
    )
    try:
        deadline = time.monotonic() + 180
        while time.monotonic() < deadline and process.poll() is None:
            boot = subprocess.run(
                ["adb", "-s", serial, "shell", "getprop", "sys.boot_completed"],
                capture_output=True, text=True, timeout=15,
            )
            if boot.stdout.strip() == "1":
                verify(serial)
                return
            time.sleep(2)
        raise RuntimeError(f"Failed to boot {image.stem}")
    except Exception:
        # Capture failures before the disposable emulator and its crash buffers disappear.
        try:
            logs = subprocess.check_output(
                ["adb", "-s", serial, "logcat", "-d", "-b", "crash", "-b", "system",
                 "-b", "events", "-b", "main", "AndroidRuntime:E", "DEBUG:F", "ActivityManager:I",
                 "am_anr:I", "am_crash:I", "am_kill:I", "TestRunner:I", "*:S"],
                text=True, errors="replace", timeout=15,
            )
            print("\n".join(logs.splitlines()[-300:]))
        except (OSError, subprocess.SubprocessError) as error:
            print(f"Could not collect emulator logs: {error}")
        raise
    finally:
        process.terminate()
        process.wait(timeout=30)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    device = parser.add_mutually_exclusive_group(required=True)
    device.add_argument("--serial")
    device.add_argument("--managed", choices=("29", "37"))
    args = parser.parse_args()
    if args.managed:
        verify_managed(args.managed)
    else:
        verify(args.serial)
