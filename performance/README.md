# LibChecker performance history

Run `python3 performance/perf.py` from the repository root with Python 3.10+
and the standard library. Use `--home DIR` before the command or set
`LC_PERF_HOME` to override `~/.libchecker/performance`. The default is shared
across local checkouts and survives Gradle clean. Back up the whole directory
with the tool stopped. It can contain private app inventories and device IDs.

## Typical session

```sh
python3 performance/perf.py list
python3 performance/perf.py history zip.exact_entry_lookup
python3 performance/perf.py baseline zip.exact_entry_lookup
# If no usable reference exists, collect before editing. Run again after editing.
python3 performance/perf.py run zip
# Only after reviewing correctness and accepting the result
python3 performance/perf.py promote RUN_ID --scenario zip.exact_entry_lookup
```

`baseline` exits 0 on a compatible candidate, 1 on a miss and 2 on errors.
`history` shows all environments newest first. An approval pins one scenario
and exact context until another run replaces that approval. Omitting
`--scenario` promotes every result in the run. Without approval the newest
matching experiment is a provisional reference. Import time does not establish
measurement order. Preserve the original file modification time when copying.

SQLite stores run metadata, per-scenario metrics and approvals. Each run also
gets `artifacts/RUN_ID/` with its original input, attachments and a Markdown
comparison frozen at collection time. The same source, modification time,
context, metadata and attachments can be reimported idempotently. Inspect the
source for raw samples where available. The ZIP test produces eight medians per
implementation in a single CSV. Compare `after_ms` across revisions. The CSV's
`before_ms` is the test's own reference implementation. The JVM runner requests
a fresh Gradle execution and records the host Java version.

## Android

```sh
python3 performance/perf.py baseline detail.gms --serial SERIAL --workload rules50-en-warm
python3 performance/perf.py run snapshot.room --serial SERIAL --workload fixture-v1
```

Use the same meaningful workload label for unchanged inputs. Include relevant
rules, locale, settings, snapshot fixture, cache state and compilation setup.
Change it when any unobserved input changes. The tool adds the device serial,
OS fingerprint, ART package version, configured peak refresh rate and test
source digest. Direct detail scenes use target package versions. Inventory
scenes use a sorted installed package/version digest. Room uses a generated
fixture. Feature filters scan LibChecker itself, so its APK is part of the
input. A rebuilt APK can invalidate this particular comparison.

`run` assumes matching FOSS target and test APKs already installed from the
checkout. It checks debuggability and records installed target hashes. Verify
the flavor and APK provenance separately. Git SHA, branch and working-tree
digest describe the checkout at invocation. They do not prove APK provenance.
The tool does not install, uninstall or restore apps. Follow root device and
instrumentation timing rules. Restore the latest debug build in place after
benchmark validation.

- Macrobenchmark covers every method listed by `list` in the six benchmark
  classes. Run one method by ID with the non-debuggable FossBenchmark target.
  Jetpack's existing recorder writes to Android/media. Only with an explicit
  user exception to the device output rule, add `--allow-jetpack-media` to
  `run`. Otherwise import an existing host report. The recorder saves the log
  and enriched JSON. Jetpack traces remain on device unless separately copied.
- FossDebug instrumentation supports `chart.kotlin`, `snapshot.room` and
  `features.filters`. Use the debug target plus its test APK. Logs must contain
  successful raw `am instrument -w -r` output and complete sample sets.
  Kotlin chart results preserve cold/warm splits and check the recorded
  cohort and output digest. The paired tests retain both implementations.
- `baseline` can preflight most device contexts before installing a benchmark
  APK. Report-only facts such as the Kotlin cohort are checked after recording.
  The configured refresh rate and battery temperature are proxies. Confirm
  actual display mode, thermal state and background load for sensitive tests.

## Import existing measurements or add a new probe

```sh
python3 performance/perf.py import macro complete.json --context context.json --metadata metadata.json --attach instrumentation.log
python3 performance/perf.py import instrumentation run.log --context context.json
python3 performance/perf.py import zip app/build/reports/zip-optimization-benchmark.csv
python3 performance/perf.py import custom result.json --context context.json --attach trace.perfetto-trace
python3 performance/perf.py baseline apk.scan --kind custom --context context.json
```

Use a JSON object for context. Every field participates in exact matching.
For example, a custom host benchmark can use this `context.json`.

```json
{
  "device": "mac-mini-1", "os": "macOS-27.3-arm64", "variant": "FossDebug",
  "compilation": "JDK-27.0.1", "dataset": "sha256-of-fixture",
  "version": "scan-v1", "cache": "cold"
}
```

Supply the original `art` version for Android imports. Macro reports supply
`os` from the build fingerprint and can supply `art`. Set `compilation` to
the requested test mode (currently `"None"` for the registered macro tests).
Jetpack's reported package compilation status is checked separately during
comparison. Use strings for these fields. Conflicting values are rejected. For matching
automatic runs use the exact context printed by the original run. Import
unidentified old reports without context for history only. Never invent
missing fields. A multi-scenario import shares one context. Split reports if
their inputs differ. Use optional `metadata.json` for non-matching fields
such as `{"git":"original-sha","temperature":31.5}` in degrees Celsius.

Custom probes register their scenario names on import. Put units in metric
names. Use a finite number or a nonempty array of samples summarized by its
median. Supply a stable correctness digest for the run where possible.

```json
{
  "scenarios": {"apk.scan": {"elapsed_ms": [21, 22, 20], "peak_bytes": 123456}},
  "output": "digest-of-sorted-results"
}
```

Bump the scenario version when changing measurement semantics. Changed outputs,
report facts or metric sets suppress deltas. Check correctness before approving
any run. Changes are signed arithmetic differences, with percentage points for
over-budget frames and absolute changes for zero baselines or frame overruns.
Age over 30 days or battery temperature drift of at least 3 °C produces a warning.
Treat small differences as inconclusive until repeated under matched conditions.

To extend executable coverage update `collectors.py`, `runner.py` and the
offline contracts. Run `python3 -m unittest discover -s .github/scripts/tests -p 'test_*.py'`.
