# Android validation: isolation and phone checks

## Emulator cases

The CI and pre-commit requirements in [.github/AGENTS.md](../.github/AGENTS.md) still apply.
Phone checks supplement them. Never accept a successful retry as evidence that a failure
was fixed. Keep the first report, head/merge SHA, API, ABI, GPU backend and ordered predecessors.

For the API 29 backup regression, use the same APK pair, offline mode and a fresh,
disposable emulator for each comparison. On API 29 check the process heap before testing.
Run these groups separately (the package prefix is `com.absinthe.libchecker.`):

1. `domain.snapshot.backup.ui.SnapshotBackupLifecycleInstrumentedTest#cancellingRecreatedScopeResumesRestoreWithoutOpeningAPicker`.
2. The entire lifecycle class.
3. `SnapshotRestoreConfirmationInstrumentedTest` then the lifecycle class.
4. The ordered output of `python3 .github/scripts/core_android_tests.py 29` up to and including the lifecycle class.
5. The same prefix in two instrumentation processes, breaking immediately before
   the lifecycle class. The second process shares the first process's app data.
   Compare the failure signature and cost including process startup, not just a test's time.

Do not change the canonical filters for this probe. Compare the same sequence on API 37
and a cold AVD with supported renderers when possible. Compare the actual TestRunner
order, not just the requested order. A RenderThread abort with EGL_BAD_CONTEXT
identifies the immediate failure, not the original reason for lost graphics state.
Check the crash buffer and the failing case's logcat. A boot or heap preflight
failure is not a failed test or a pass. Do not mask a rendering failure by globally
turning off acceleration. Use the affected full suite for final verification.

The isolated restore command remains `python3 .github/scripts/database_restore.py --managed 29`
(or 37). The three phases share one disposable installation in order: first scan and
permission-reference navigation; on API 31+, bundled → updated rule and a reopened split;
then restore with live observers and cold read in a new process. An earlier failure
prevents all later phases. Never run this journey on a personal device.

The API 37 restore copy cold-boots without loading or saving a Quick Boot snapshot.
It must report boot completion, a registered phone service, API 37 and 16 KB pages
before installing the APKs. API 29 retains the managed snapshot for both the heap
probe and restore. When reproducing CI locally, use the same `GPU_MODE` as the
Gradle managed device; a renderer change can silently invalidate its snapshot.
If both API 29 ABIs are present, local runs select x86 and GitHub Actions selects
x86_64, matching the Gradle configuration.

## Explicitly selected development phone

Start with `adb devices`. Replace SERIAL with exactly one device. Keep the phone
unlocked, use the target debug package, and keep the original data and keystore.
Use a dedicated development device for tests that interact with real app lists,
preferences and recent visits. No uninstall, clear-data, personal restore or automatic
downgrade. Keep raw local reports private. The only temporary shell output path is
`/data/local/tmp`; do not place exports in shared storage.

```sh
python3 .github/scripts/device_checks.py --serial SERIAL --profile smoke --preview
python3 .github/scripts/device_checks.py --serial SERIAL --profile integration --preview
python3 .github/scripts/device_checks.py --serial SERIAL --preview
```

Preview reads API and page size without installing or launching anything. Remove
`--preview` only on the intended test phone. Smoke (API 29+) uses the PR smoke
selection. Integration (API 29+) adds domain flows, filtered by API, excluding
the screenshot profile and disposable restore. Full (default, API 37+) retains
the entire existing list and screenshots. Each instrumentation run installs both
debug APKs with `-r -t`, uses offline and developmentPhone, and rejects missing,
extra, repeated, skipped or failed results. An interrupted run is not a pass.

### Acceptance checklist

Record APK revision, build variant, API/page size, workload, locale, cache state
and the first result. Report blocked/not applicable items rather than claiming
a phone pass from test discovery or emulator output alone.

- Cold start → finish a real package scan → search an installed complex app
  (e.g. Google Play services) → open details → back to the same filtered list.
- Check split ownership, ABI/native entries, permissions and tab switching.
  Long press a permission → references → open a real member → back to the same filter.
- Use controlled snapshot fixtures for capture, comparison and round-trip import.
  Cancel a backup choice across recreation and verify no second picker. Never
  replace the phone database or user snapshots. Check the export's icon, entries
  and progress using a temporary test fixture, not shared storage.
- Fling a long app list, jump to top, switch tabs and open the statistics treemap.
  Exercise selection, keyboard open/close, dense labels and return navigation.
  Record visible glitches separately from timings. These manual checks are
  not implied by the programmatic selector list.

### Performance is separate

Use [performance history](../performance/README.md) with the same device, workload,
variant and matching context. This entry never installs APKs or promotes a baseline.

```sh
python3 performance/perf.py list
python3 performance/perf.py history detail.gms
python3 .github/scripts/device_checks.py --serial SERIAL --profile performance --scenario detail.gms --workload WORKLOAD
```

The default is baseline lookup (exit 1 means no match). Only add `--measure`
to collect on a prepared development target. Debug instrumentation such as
`chart.kotlin` and `features.filters` needs matching debug APKs. Macro scenarios
such as `list.scroll`, `detail.gms.native` and `statistics.reference` need the
benchmark target and **separate explicit authorization** for Jetpack media output
before adding `--allow-jetpack-media`. Otherwise import existing reports. Never
switch a personal installation to a different variant automatically.

## CI evidence

The per-case cache still covers up to 30 attempts. Attempt statistics additionally
retain up to 512 job attempts per cache lineage. Compare only matching API, profile,
shard/suite, OS, architecture, image family and GPU configuration; the revision
summary narrows this further to the checked-out SHA. The cache is best-effort:
PR scopes, eviction, workflow changes and concurrent saves may split history.
Download the sanitized `android-*-statistics-api-*` artifacts for longitudinal
analysis, deduplicating by run ID, attempt and context. Do not combine private logs.

First-pass denominators include only observed attempt 1 jobs. A recovered boot
counts against first-pass reliability. Retried jobs retain separate results.
P50/P95 use summed timed stages, not workflow wall clock. Skips and missing
cases are reported separately, not counted as one failure each after a crash.
Only attribute ASSERTION, UI_TIMEOUT, FIXTURE, APP_CRASH, RENDER_CRASH,
EMULATOR_BOOT, DEVICE_OFFLINE or WATCHDOG with evidence. INCOMPLETE indicates
missing completion/coverage; UNKNOWN means the available evidence is insufficient.
Raw device identifiers, test messages, inventories and logcat are not part of
attempt statistics. A diagnostic failure cannot pass a failed test.

Collect at least two weeks of comparable first attempts before changing
timeouts, process isolation or scheduling. Show observed date range, sample
size and cache gaps. No automatic quarantine, retry or policy changes.
