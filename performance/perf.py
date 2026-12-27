"""Local LibChecker performance history. See performance/README.md for data contracts."""
import argparse
from contextlib import closing
import json
import os
from pathlib import Path
import sqlite3
import subprocess

from collectors import MACRO, TESTS, ZIP, selector
from history import History, missing
from runner import environment, run

KINDS = ("macro", "instrumentation", "zip", "custom")


def load(path):
    data = json.loads(path.read_text(encoding="utf-8")) if path else {}
    if not isinstance(data, dict):
        raise ValueError("Expected a JSON object")
    return data


def show(row):
    context = json.loads(row["context"])
    gaps = missing(row["kind"], context)
    state = "approved" if row["approved"] else "experiment"
    if gaps:
        state = "history only, missing " + ", ".join(gaps)
    print(row["id"], row["measured"], row["scenario"], state)
    print("  context", row["context"])
    print("  metadata", row["metadata"])
    print("  facts", row["facts"])
    print("  metrics", row["metrics"])
    print("  artifact", row["artifact"])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--home", type=Path, default=os.getenv("LC_PERF_HOME", "~/.libchecker/performance"))
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("list")
    history = commands.add_parser("history")
    history.add_argument("scenario", nargs="?")
    promote = commands.add_parser("promote")
    promote.add_argument("run")
    promote.add_argument("--scenario")
    ingest = commands.add_parser("import")
    ingest.add_argument("kind", choices=KINDS)
    ingest.add_argument("source", type=Path)
    ingest.add_argument("--metadata", type=Path, help="Original revision, temperature, APK hashes etc.")
    ingest.add_argument("--attach", type=Path, action="append", default=[])
    baseline = commands.add_parser("baseline")
    baseline.add_argument("--kind", choices=KINDS)
    execute = commands.add_parser("run")
    execute.add_argument("--allow-jetpack-media", action="store_true")
    for sub in (baseline, execute):
        sub.add_argument("scenario")
        sub.add_argument("--serial")
        sub.add_argument("--workload")
    for sub in (baseline, ingest):
        sub.add_argument("--context", type=Path, help="JSON matching fields")
    args = parser.parse_args()
    if args.command == "list":
        for name in MACRO:
            print(name, selector(name))
        for name, method in TESTS.items():
            print(name, method)
        for key in ZIP:
            print("zip." + key, "(run zip)")
        return
    try:
        store = History(args.home.expanduser())
        with closing(store.db):
            if args.command == "history":
                for row in store.rows(args.scenario):
                    show(row)
            elif args.command == "promote":
                print("Approved", args.run, *store.promote(args.run, args.scenario))
            elif args.command == "baseline":
                if args.context:
                    if not args.kind:
                        parser.error("--context requires --kind")
                    kind, context = args.kind, load(args.context)
                else:
                    kind, context, _ = environment(args.scenario, args.serial, args.workload)
                row, reason = store.baseline(args.scenario, kind, context)
                print(reason)
                if row:
                    show(row)
                else:
                    return 1
            else:
                if args.command == "import":
                    result = store.record(args.kind, args.source, load(args.context),
                                          load(args.metadata), args.attach)
                else:
                    result = run(store, args)
                key, report = result
                print(report)
                print(store.home / "artifacts" / key / "comparison.md")
    except (OSError, ValueError, TypeError, KeyError, AttributeError, sqlite3.Error,
            subprocess.CalledProcessError) as error:
        parser.error(str(error))


if __name__ == "__main__":
    raise SystemExit(main())
