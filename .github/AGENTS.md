# CI and verification

- When adding or updating workflow actions, run `gh actions-lock` and verify
  with `gh actions-lock --no-fix`. Commit the generated lockfile alongside the
  workflow. Reference local composite actions with `$/.github/actions/…`
  so their external dependencies are included in the caller's lock entry.
- Keep triggers, matrix outputs, `CI Required` and the publication queue in
  `workflows/android.yml`. Only call `workflows/publish.yml` through the
  gated publish job. Pass publishing secrets explicitly, never signing keys.
- Full CI runs workflow-script tests, `spotlessCheck`, and separate
  `assembleFossRelease`/`assembleMarketRelease` builds.
  Nightly CI runs checks and both emulator suites. Release builds and publishing
  run only on their existing push, PR or manual paths.
- Gradle writes `app/build/outputs/release-info.json` for release builds and
  copies it into each distribution. Keep version and stable decisions in Gradle.
  Validate the actual APK with `read_apk_info.py` before uploading. Exercise
  dev-to-stable transitions with `python3 .github/scripts/test_release_tags.py`.
- Stable requires the exact base version tag on HEAD. Pushing a numeric three-
  or four-part release tag triggers both flavors. Only master and matching tags
  can publish. Keep tag runs independent and queue all assets publications.
- Publication requires the release keystore and the pinned APK certificate in
  `read_apk_info.py`. Verify any key rotation against a trusted release before
  updating the pin. Local and verification-only builds may use debug signing.
- `prepare_release_assets.py` validates the downloaded pair before publication.
  Publish both branches from linked worktrees in one atomic push before notifying Telegram.
  Preserve each assets branch's existing stable metadata when its tag is current.

## PR validation plans

- Run `python3 .github/scripts/ci_plan.py --base BASE_SHA --head HEAD_SHA`
  with full commit IDs and complete history. CI checks the merge parents and
  computes the merge-base diff locally. Moves count as deletions and additions.
  Missing history, unusual files, unrecognized paths and CI changes require
  full checks or block the run. Never infer required tests from JUnit output.
- Repository variable `LC_PR_CI_MODE`: `shadow` shows the proposal but runs full;
  `light` reduces only allowlisted documentation and benchmark scripts to the
  Python and Ruby contracts; `targeted` also enables Android subsets (default). Use
  `full` to roll back on the next run. An unrecognized value runs full.
  Pass `--mode` for a local preview. A `ci:full` label present when a PR event
  fires forces full; labeling alone does not trigger CI. Run Android CI manually
  on a branch with the default verification-only input for full checks without
  distribution. Dispatch, master, tag and nightly runs never use a PR plan.
- Android subsets keep static/architecture checks, JVM coverage and both APK
  builds. API 37 uses one runner for Smoke plus the union of impacted domains
  and screenshot coverage. Monitor changes add API 29. Backup/restore,
  migration, core analysis, snapshot algorithms, packaging and test infrastructure
  require full. Preview selectors with
  `python3 .github/scripts/core_android_tests.py 37 --profile smoke,home,screenshot`.
  Keep domain membership in `android_test_profiles.py` and executable order in
  `core_android_tests.py`. CI verifies every method of selected whole classes
  against Kotlin declarations or explicit parameter contracts. Update the
  per-shard count contract deliberately when adding tests.
- Require the fixed `CI Required` status in branch protection, not individual
  matrix rows. Verify it with full and reduced PRs before retiring legacy
  required contexts. Missing, cancelled or unexpectedly skipped jobs must fail.
  Publishing additionally depends directly on all original jobs and a full plan.
  When [local pre-commit checks](../AGENTS.md#verification) are needed, run
  the full `managed_checks.py` suite. The real-device reuse rule is local only.

## JVM coverage

- The Ubuntu unit job runs `compileCommonMainKotlinMetadata`, `jvmTest`
  and `linuxX64Test` for analysis, shared and snapshot. Archive the JVM
  and Native XML results separately.

- Generate coverage with `./gradlew -PunitCoverage :shared:jacocoTestReport :app:createFossDebugUnitTestCoverageReport`.
  Shared coverage includes both the standalone suite and FossDebug execution data.
- JVM coverage summaries include executable changed lines on PRs. For a local
  comparison run `python3 .github/scripts/unit_coverage.py HEAD` after generating
  the coverage report. Instrumentation coverage is separate.
- Keep required architecture test names in `.github/scripts/unit_coverage.py` aligned with [app checks](../app/AGENTS.md).

## Managed Android tests

- `actions/android-tests` exposes individual preparation, heap, test and
  report outcomes. Keep the timed restore and row completion check in the
  caller: a failed test must not suppress a planned restore after successful
  setup. `actions/android-diagnostics` runs after the completion check.
- See [Android validation](../docs/android-validation.md) for controlled
  predecessor and process isolation probes, phone profiles, the manual
  acceptance checklist and interpretation of attempt statistics.
  Restore runs fresh-install, rules-integration (API 31+) and database-restore
  in order on one disposable installation. Do not retry failed cases.
  The fixed CI Required gate never depends on successful diagnostics.
  Keep private identifiers, log messages and inventories out of timing caches.

- CI core instrumentation uses isolated Android 10 (API 29, x86_64) and Android 17
  (API 37, 16 KB pages) emulators. On full PRs, API 29 detail runs restore after
  its tests on a fresh read-only AVD copy using the same build. Its database
  suites run in core. API 37 and non-PR runs keep separate restore jobs.
  Keep all checks in the publication dependency and require fresh
  reports from every test shard. PR Gradle caches are scoped to the merge ref.
  Only PR emulator jobs set `LC_PR_EMULATOR=true`. Their disposable FossDebug
  APK uses the base version plus `.dev.ci` so changing only Git history does
  not invalidate BuildConfig and manifest inputs. Identify the tested build
  by the PR head and merge SHA in the job summary. Never use this flag for
  release builds, JVM tests, local installs or nightly runs.
  API 29 checks the app process heap on a read-only copy (port 5584) before
  testing. Only a confirmed 16 MiB fallback (app heap probe or a system_server
  OOM with that growth limit during preflight) warrants recreating the boot snapshot.
  Do not retry an actual test failure. CI runs Gradle through
  `android_watchdog.py` on a dedicated runner. It reads TestRunner events and
  fresh UTP logs. The heartbeat is informational. An active case warns at 30 s,
  logs Java stacks at 75 s and triggers host diagnostics at 90 s. The default
  stall limit is 180 s. Keep the cold HomeSearchJourneyTest budget aligned with
  restore (540 s). Add exceptions only for measured, bounded workflows.
  Only confirmed pre-test boot failures may retry once. For stalls inspect the
  job's diagnostics artifact before rerunning. `case-statistics.json` summarizes
  up to 30 cached attempts per API and shard. Cache misses restart the history.
  Only fresh JUnit reports satisfy coverage, even when the watchdog observed
  every test. Standalone restore jobs have a 20-minute budget
  including build and setup, with 10 minutes for the restore step. Check the
  last START without DONE in the job log to identify a stalled stage.
  With `ANDROID_HOME` set and adb on PATH, the local pre-commit command is
  `python3 .github/scripts/managed_checks.py`. It runs only API 29. Restore
  starts on a disposable copy (port 5580) when a fresh UTP log for
  `AppListPreparationInstrumentedTest` indicates that the initial UI cases
  have finished. If the log is unavailable, restore follows a successful
  suite. Both the fresh reports and restore must pass. Use `--serial` to
  diagnose contention.
  Add `--both` for local CI parity. This passes separate ordered filters to
  one Gradle build and runs both isolated restores (ports 5580 and 5582).
  For newer Android coverage on a selected, unlocked development phone use
  `python3 .github/scripts/device_checks.py --serial SERIAL`. It detects the
  installed SDK, updates the debug and test APKs in place and runs the full
  newer core list, including screenshots. Use `--preview` for a read-only
  selection check. Smaller phone profiles never replace full CI. The runner temporarily enables a
  disabled debug APK analysis activity and restores its state on finish.
  The bundled rules test uses a private temporary store on phones so installed
  rule updates remain intact. Keep raw reports under
  `app/build/reports/device-core/`. Do not run fresh-install restore on a phone.
  To run one managed suite separately, use
  `python3 .github/scripts/core_android_tests.py "$API" --run`. Append options
  such as `--dry-run` after `--run`.
  The core and restore launchers set `offline=true`. Automatic app and rule
  checks return no update and optional library descriptions default to 404.
  Other HTTP calls using the default proxy selector
  must use a loopback fixture or a fake. Run live network probes separately.
  Keep JVM-compatible transport contracts in `app/src/sharedTest/kotlin` when
  they also need to run on both Android versions.
  If setup reports `ERROR_IMAGE_MISSING` after installing an SDK image that
  exists on disk, retry with `--no-daemon` to refresh SDK discovery.
  Full PRs split each API across core and detail runners by package. Keep all
  selectors for a class together, preserve their order and verify each shard
  with its own filter. The shards must be disjoint and cover the full list.
  Local, scheduled, manual and push runs use one full instrumentation run
  per API in CI order.
  Require a successful Gradle run and verify its own fresh JUnit reports;
  missing or skipped cases fail CI. Never count reports from a prior run.
  Use generated APK fixtures and exported Room schemas for deterministic inputs.
  Check for missing or skipped tests with `python3 .github/scripts/core_android_tests.py "$API"
  "app/build/outputs/androidTest-results/managedDevice/debug/flavors/foss/coreApi$API"`.
  For a separate manual restore, run `python3 .github/scripts/database_restore.py --managed "$API"`
  with ANDROID_HOME set. It boots a disposable copy for first launch and real
  in-process database restore, including a subsequent cold read.
  API 37 runs `CoreScreenshotTest` against `app/src/androidTest/assets/screenshots/`.
  After a mismatch, inspect the actual PNG and same-size pixel diff under the report's
  `screenshots/` directory before updating a baseline. CI archives these files.

- When investigating CI failures, inspect the failing run's JUnit and logcat
  artifacts. If a test passes alone, reproduce with preceding tests in the
  same process. Verify the fix with the full affected suite, not a passing
  retry of just the failed cases.

For benchmark scripts and device output permissions, see [macrobenchmark guidance](../macrobenchmark/AGENTS.md).
