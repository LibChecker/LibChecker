"""Supervise one managed-device Gradle invocation on a dedicated CI runner."""

import argparse
from concurrent.futures import ThreadPoolExecutor
import json
import os
import re
import signal
import subprocess
import time

from android_history import event as record_event
from core_android_tests import ROOT

REPORTS = ROOT / "app/build/outputs/androidTest-results/managedDevice/debug/flavors/foss"
ARTIFACTS = ROOT / "app/build/reports/android-watchdog"
EVENT = re.compile(r"TestRunner\s*:\s+(started|finished|failed|ignored): (.+)\((com\.absinthe\.libchecker\.[\w.]+)\)$")
# A cold scan can advance for five minutes, followed by three UI waits.
LIMITS = {"com.absinthe.libchecker.domain.home.HomeSearchJourneyTest#searchOpensMatchingDetailAndBackRestoresResult": 540}
BOOT_FAILURE = re.compile(r"failed to (?:boot|start) (?:the )?(?:emulator|avd)|emulator failed to (?:boot|start)|timeout waiting for emulator to boot", re.I)


def capture(*args, timeout=8):
    try:
        return subprocess.check_output(["adb", *args], timeout=timeout, stderr=subprocess.PIPE)
    except (OSError, subprocess.SubprocessError) as error:
        print(f"adb {args} unavailable: {error}", flush=True)
        return b""


def fresh(path, epoch):
    try:
        return path.stat().st_mtime_ns >= epoch
    except FileNotFoundError:
        return False


def emulators():
    return dict(re.findall(r"^(emulator-\d+)\s+(\w+)", capture("devices").decode(), re.M))


def diagnose(serial, directory):
    directory.mkdir(parents=True, exist_ok=True)
    (directory / "devices.txt").write_bytes(capture("devices", "-l"))
    if not serial:
        return
    commands = {
        "screen.png": ["exec-out", "screencap", "-p"],
        "logcat.txt": ["logcat", "-d", "-b", "all", "-t", "3000"],
        "activities.txt": ["shell", "dumpsys", "activity", "activities"],
        "anr.txt": ["shell", "dumpsys", "activity", "lastanr"],
        "memory.txt": ["shell", "dumpsys", "meminfo", "com.absinthe.libchecker.debug"],
        "threads.txt": ["logcat", "-d", "-s", "LCWatchdog:I"],
    }

    def collect(item):
        name, command = item
        (directory / name).write_bytes(capture("-s", serial, *command))

    with ThreadPoolExecutor(max_workers=len(commands)) as pool:
        list(pool.map(collect, commands.items()))


class Progress:
    def __init__(self, now):
        self.last = self.heartbeat = now
        self.current = None
        self.seen = set()
        self.indices = {}
        self.starts = {}
        self.total = "?"
        self.files = set()
        self.running = self.warned = self.diagnosed = False
        self.boot_error = False
        self.offline = False

    def advance(self, now):
        self.last = now
        self.warned = self.diagnosed = False

    def gradle(self, output, now):
        if not self.running and "Running tests on devices:" in output:
            self.running = True
            self.advance(now)
        if not self.running and "> Task " in output:
            self.advance(now)
        if BOOT_FAILURE.search(output) or (self.offline and "device offline" in output.lower()):
            self.boot_error = True

    def events(self, lines, now, *, archived=False):
        # Logcat snapshots overlap and UTP can flush a case after the next start.
        for line in lines:
            if count := re.search(r"LCWatchdog\s*:\s+tests=(\d+)$", line):
                self.total = count[1]
            match = EVENT.search(line.rstrip())
            if not match:
                continue
            event, method, owner = match.groups()
            case = f"{owner}#{method}"
            if (case, event) in self.seen:
                continue
            self.seen.add((case, event))
            self.running = True
            duration = ""
            if timestamp := re.match(r"(\d+\.\d+)\s", line):
                seconds = float(timestamp[1])
                if event == "started":
                    self.starts[case] = seconds
                elif event == "finished" and case in self.starts:
                    duration = f" ({seconds - self.starts[case]:.2f}s)"
            if event == "started" and not archived and (case, "finished") not in self.seen:
                self.current = case
            elif event == "finished" and self.current == case:
                self.current = None
            # An older case may flush after the current test has already stalled.
            if not self.current or self.current == case:
                self.advance(now)
            number = self.indices.setdefault(case, len(self.indices) + 1)
            print(f"[{number}/{self.total}] {event} {case}{duration}", flush=True)

    def reports(self, directory, epoch, now):
        for path in directory.glob("logcat-*.txt"):
            if path in self.files or not fresh(path, epoch):
                continue
            try:
                with path.open(errors="replace") as stream:
                    lines = [line for line in stream if "TestRunner" in line and line.endswith("\n")]
            except FileNotFoundError:
                continue
            # UTP can expose a start before adb is available. Preserve its case
            # budget, but never let delayed output replace a newer live test.
            finished = any("finished:" in line and EVENT.search(line) for line in lines)
            if finished:
                self.files.add(path)
            if finished or self.current is None:
                self.events(lines, now, archived=finished)

    def tick(self, now, state):
        elapsed = now - self.last
        label = self.current or ("instrumentation" if self.running else "build/setup")
        limit = LIMITS.get(self.current, 180 if self.seen else 300 if self.running else 900)
        if now - self.heartbeat >= 15:
            print(f"[watchdog] {label} idle={elapsed:.0f}/{limit}s device={state}", flush=True)
            self.heartbeat = now
        if elapsed >= limit:
            return "stop"
        if self.running and elapsed >= 90 and not self.diagnosed:
            self.diagnosed = True
            return "diagnose"
        if self.current and elapsed >= 30 and not self.warned:
            self.warned = True
            print(f"::warning::Slow Android test {label} ({elapsed:.0f}s)", flush=True)

    def can_retry(self, directory, epoch):
        # Never infer a boot failure from silence, a missing device or a test timeout.
        return self.boot_error and not self.running and not self.seen and not any(
            fresh(p, epoch) for pattern in ("TEST-*.xml", "logcat-*.txt")
            for p in directory.rglob(pattern)
        )


def stop(process):
    if process.poll() is None:
        try:
            os.killpg(process.pid, signal.SIGTERM)
        except ProcessLookupError:
            process.wait()
            return
        try:
            process.wait(timeout=10)
        except subprocess.TimeoutExpired:
            os.killpg(process.pid, signal.SIGKILL)
            process.wait()


def supervise(command, api, attempt):
    directory = REPORTS / f"coreApi{api}"
    phase = "setup" if f":app:coreApi{api}Setup" in command else "tests"
    output = ARTIFACTS / f"{phase}-{attempt}"
    output.mkdir(parents=True, exist_ok=True)
    excluded = set(emulators())
    marker = ARTIFACTS / f"{phase}-started"
    marker.touch()
    epoch = marker.stat().st_mtime_ns
    progress = Progress(time.monotonic())
    serial = None
    log = output / "gradle.log"
    with log.open("wb") as writer, log.open(errors="replace") as reader:
        process = subprocess.Popen(command, stdout=writer, stderr=subprocess.STDOUT, start_new_session=True)
        try:
            while True:
                status = process.poll()
                now = time.monotonic()
                chunk = reader.read()
                print(chunk, end="", flush=True)
                progress.gradle(chunk, now)
                if status is not None:
                    progress.reports(directory, epoch, now)
                    retry = status != 0 and progress.can_retry(directory, epoch)
                    if retry:
                        reason = "DEVICE_OFFLINE" if progress.offline else "EMULATOR_BOOT"
                        record_event(phase, reason, 0, signal=True)
                    return status, retry
                devices = emulators()
                new = set(devices) - excluded
                if not serial and len(new) == 1:
                    serial = new.pop()
                state = devices.get(serial, "absent")
                progress.offline = state == "offline"
                if state == "device" and phase == "tests" and not fresh(directory / f"TEST-coreApi{api}.xml", epoch):
                    logs = capture("-s", serial, "logcat", "-d", "-v", "epoch", "-s", "TestRunner:I", "LCWatchdog:I", timeout=2)
                    progress.events(logs.decode(errors="replace").splitlines(), now)
                progress.reports(directory, epoch, now)
                action = progress.tick(now, state)
                if action:
                    stalled = output / f"stall-{len(progress.seen)}"
                    stalled.mkdir(parents=True, exist_ok=True)
                    (stalled / "status.txt").write_text(
                        f"{action} {progress.current or 'no active case'} device={state} idle={now - progress.last:.1f}s\n"
                    )
                    print(f"[watchdog] {action}: {progress.current or 'no progress'}", flush=True)
                    if not progress.diagnosed or action == "diagnose":
                        diagnose(serial, stalled)
                    if action == "stop":
                        record_event(phase, "DEVICE_OFFLINE" if state == "offline" else "WATCHDOG", now - progress.last, signal=True)
                        if progress.current:
                            marker.with_suffix(".timeout").write_text(json.dumps({
                                "case": progress.current, "elapsed": now - progress.last, "state": state,
                            }))
                        print(f"::error::Android watchdog deadline exceeded ({state}, {progress.current or phase})", flush=True)
                        return 124, False
                time.sleep(2)
        finally:
            stop(process)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("api", type=int, choices=(29, 37))
    parser.add_argument("command", nargs=argparse.REMAINDER)
    args = parser.parse_args()
    if not args.command:
        parser.error("Provide a Gradle command")
    for attempt in (1, 2):
        began = time.monotonic()
        status, retry = supervise(args.command, args.api, attempt)
        phase = "setup" if f":app:coreApi{args.api}Setup" in args.command else "instrumentation"
        record_event(phase, "PASS" if not status else "FAILED", time.monotonic() - began)
        if not retry or attempt == 2:
            return status
        print("::warning::Emulator boot failed before instrumentation, retrying once", flush=True)


if __name__ == "__main__":
    raise SystemExit(main())
