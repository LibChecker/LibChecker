# CI and verification

- CI runs workflow-script tests, `spotlessCheck`, and separate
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

## JVM coverage

- Generate coverage with `./gradlew -PunitCoverage :app:createFossDebugUnitTestCoverageReport`.
- JVM coverage summaries include executable changed lines on PRs. For a local
  comparison run `python3 .github/scripts/unit_coverage.py HEAD` after generating
  the coverage report. Instrumentation coverage is separate.
- Keep required architecture test names in `.github/scripts/unit_coverage.py` aligned with [app checks](../app/AGENTS.md).

## Managed Android tests

- CI core instrumentation uses isolated Android 10 (API 29) and Android 17
  (API 37, 16 KB pages) emulators. Set `API=29` or `API=37`, then run
  `./gradlew ":app:coreApi${API}FossDebugAndroidTest" "-Pandroid.testInstrumentationRunnerArguments.class=$(python3 .github/scripts/core_android_tests.py "$API")"`.
  In PowerShell, set `$API=29` or `$API=37` and run
  `python3 .github/scripts/core_android_tests.py "$API" --run` instead. It passes
  the full class list to `gradlew.bat` without exceeding the command line limit.
  Append Gradle options such as `--dry-run` after `--run`.
  If setup reports `ERROR_IMAGE_MISSING` after installing an SDK image that
  exists on disk, retry with `--no-daemon` to refresh SDK discovery.
  Run each API's full selector list in CI order in one instrumentation run.
  Require a successful Gradle run and verify its own fresh JUnit reports;
  missing or skipped cases fail CI. Never count reports from a prior run.
  Use generated APK fixtures and exported Room schemas for deterministic inputs.
  Check for missing or skipped tests with `python3 .github/scripts/core_android_tests.py "$API"
  "app/build/outputs/androidTest-results/managedDevice/debug/flavors/foss/coreApi$API"`.
  After the managed suite, run `python3 .github/scripts/database_restore.py --managed "$API"`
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
