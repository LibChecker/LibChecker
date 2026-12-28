"""Run local API 29 checks, optionally including the latest managed suite."""

import argparse
from concurrent.futures import ThreadPoolExecutor, wait
import sys
import time

from core_android_tests import ROOT, run_gradle, verify
from database_restore import verify_managed


APIS = (29, 37)
RESULTS = ROOT / "app/build/outputs/androidTest-results/managedDevice/debug/flavors/foss"


def run_core(apis, started):
    status = run_gradle(apis, ["--continue"])
    for api in apis:
        directory = RESULTS / f"coreApi{api}"
        reports = list(directory.rglob("TEST-*.xml"))
        if not reports or any(report.stat().st_mtime_ns < started for report in reports):
            print(f"Missing or stale API {api} results", file=sys.stderr)
            status = 1
            continue
        try:
            verify(directory, api)
        except SystemExit:
            status = 1
    return status


def restore(api):
    started = time.monotonic()
    verify_managed(str(api))
    print(f"API {api} restore passed in {time.monotonic() - started:.1f}s", flush=True)


def wait_for_device(core, api, started):
    # Let the startup and backup UI tests finish before the restore AVD starts
    # its cold scan. A missing UTP marker falls back to a sequential restore.
    directory = RESULTS / f"coreApi{api}"
    while not core.done():
        for marker in directory.glob("logcat-*.AppListPreparationInstrumentedTest-*.txt"):
            try:
                if started <= marker.stat().st_mtime_ns <= time.time_ns():
                    return
            except FileNotFoundError:
                continue
        wait([core], timeout=1)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--both", action="store_true", help="Also run the newer emulator and its isolated restore")
    mode.add_argument("--serial", action="store_true", help="Wait for API 29 to finish before booting its restore copy")
    args = parser.parse_args(argv)
    apis = APIS if args.both else (29,)
    started = time.monotonic()
    epoch = time.time_ns()
    with ThreadPoolExecutor(max_workers=2) as pool:
        core = pool.submit(run_core, apis, epoch)
        jobs = {}
        if not args.both and not args.serial:
            wait_for_device(core, 29, epoch)
            if not core.done():
                jobs[29] = pool.submit(restore, 29)
        status = core.result()
        print(f"Managed suites took {time.monotonic() - started:.1f}s", flush=True)
        if not status and not jobs:
            jobs = {api: pool.submit(restore, api) for api in apis}
        for api, job in jobs.items():
            try:
                job.result()
            except Exception as error:
                print(f"API {api} restore failed: {error}", file=sys.stderr)
                status = 1
    print(f"Total elapsed: {time.monotonic() - started:.1f}s", flush=True)
    return status


if __name__ == "__main__":
    raise SystemExit(main())
