# AGENTS.md

Root instructions for coding agents in this repository. Keep this file short,
operational, and focused on decisions that are easy to get wrong.

## Task scope and follow-through

- Investigation, review, and explicit planning requests produce findings or a
  plan. Requests to fix, implement, or apply an approved plan authorize that
  work, relevant local builds/tests, and in-place debug updates for requested
  device validation. Finish the implementation, fix failures caused by the
  change, and verify the affected behavior without asking again. If blocked,
  report what remains unverified and why.
- Make reasonable assumptions for reversible implementation details. Ask only
  when missing information materially changes scope or correctness, or an
  action needs authorization not already provided in the current task.
- Follow explicit user instructions over skill guidelines, within runtime
  permissions. If a skill blocks progress, name its file and quote the blocking
  instruction instead of silently adding an approval step.
- Report the result, relevant verification, and remaining blockers concisely.
  Distinguish build/test evidence from device-visible behavior.

## Core commands

Use the Gradle wrapper from the repository root. On macOS/Linux use
`./gradlew`; on Windows use `.\gradlew.bat`. CI uses `./gradlew`.
For device commands on PowerShell, set `$env:ANDROID_SERIAL = '<serial>'`
before invoking the wrapper instead of using the POSIX inline assignment.

- Format check: `./gradlew spotlessCheck`
- Apply Kotlin/Gradle formatting: `./gradlew spotlessApply`
- Fast Kotlin compile: `./gradlew :app:compileFossDebugKotlin`
- Architecture checks: run `./gradlew :app:checkArchitectureBoundaries :app:testFossDebugUnitTest --tests '*architecture.*' --tests '*RuleBundleStoreTest'`.
  Gradle checks production variant graphs and Rules asset ownership. JVM tests
  inspect compiled App dependencies and reject all boundary violations.
  Keep installation markers behind app-list synchronization. Keep the required test
  names in `.github/scripts/unit_coverage.py` aligned when renaming checks.
- JVM tests: `./gradlew :app:testFossDebugUnitTest`
  Add `--tests '<fully-qualified-test-class>'` for a focused run.
- Build a runnable debug APK: `./gradlew :app:assembleFossDebug`
- Install the default debug flavor on a connected device:
  `./gradlew :app:installFossDebug`
- Keep `com.absinthe.libchecker.debug` installed after builds, tests, and UI
  validation. Update it in place and preserve its app data; never uninstall it
  unless the user explicitly requests removal. If a test runner removes the
  debug app during cleanup, reinstall the latest debug APK before finishing.
- Manual device launch after installing debug should target
  `com.absinthe.libchecker.debug`; `com.absinthe.libchecker` may be a separate
  release install used for snapshot export/import checks.
- Release/R8/package validation: `./gradlew :app:assembleRelease`
- Market R8 rule check when full signing is blocked:
  `./gradlew :app:minifyMarketReleaseWithR8 -x :app:uploadCrashlyticsMappingFileMarketRelease`
- Jetpack Macrobenchmark targeted smoke:
  `ANDROID_SERIAL=<serial> ./gradlew :macrobenchmark:connectedFossBenchmarkAndroidTest --no-configuration-cache`
  Add `-Pandroid.testInstrumentationRunnerArguments.class=<BenchmarkClass#method>`
  to run one startup, app-list, or detail scenario.
- App instrumented test:
  `ANDROID_SERIAL=<serial> ./gradlew :app:connectedFossDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=<TestClass#method>`
- CI core instrumentation uses isolated Android 10 (API 29) and Android 17
  (API 37, 16 KB pages) emulators. Set `API=29` or `API=37`, then run
  `./gradlew ":app:coreApi${API}FossDebugAndroidTest" "-Pandroid.testInstrumentationRunnerArguments.class=$(python3 .github/scripts/core_android_tests.py "$API")"`.
  If setup reports `ERROR_IMAGE_MISSING` after installing an SDK image that
  exists on disk, retry with `--no-daemon` to refresh SDK discovery.
  Keep the selected suites self-contained. Missing suites and skipped cases fail CI.
  Use generated APK fixtures and exported Room schemas for deterministic inputs.
  After the managed suite, run `python3 .github/scripts/restart_restore.py --managed "$API"`
  with ANDROID_HOME set. It boots a disposable copy for first launch and real
  ProcessPhoenix restore. The debug restore activity is disabled by default.
  API 37 runs `CoreScreenshotTest` against `app/src/androidTest/assets/screenshots/`.
  After a mismatch, run `python3 .github/scripts/core_android_tests.py 37
  app/build/outputs/androidTest-results/managedDevice/debug/flavors/foss/coreApi37`.
  Inspect the actual PNG and same-size pixel diff under the report's
  `screenshots/` directory before updating a baseline. CI archives these files.
  Nightly CI runs checks and both emulator suites. Release builds and publishing
  run only on their existing push, PR or manual paths.
- JVM coverage summaries include executable changed lines on PRs. For a local
  comparison run `python3 .github/scripts/unit_coverage.py HEAD` after generating
  the coverage report. Instrumentation coverage is separate.
- Compare two Jetpack Macrobenchmark JSON reports using
  `python3 .github/scripts/compare_benchmarks.py baseline.json current.json`.
  Keep the same physical device, OS build, workload, and compilation mode.
  With the benchmark APKs installed and explicit permission for Jetpack's
  test-package Android/media output, run
  `python3 .github/scripts/record_benchmarks.py SERIAL HISTORY_DIR`.
  Use a persistent host directory per workload. Each run saves the raw log and
  JSON, then compares against the previous complete run for that serial.
  Each run and retry uses a fresh printed device directory. Jetpack reports
  and traces remain there for inspection and can be removed after review.
  Optional `--retry-percent N` repeats slower scenarios once and saves the
  repeat separately. Restore the debug APK in place after device validation.
- Device UI validation: prefer AndroMeld MCP Phone Screen sessions for visible
  launch, navigation, and UI-state checks. Use Gradle/adb for install and
  package-state operations only when needed. For performance/detail checks, use
  real complex packages instead of trivial sample apps when available.
- For snapshot checks, prefer importing an existing backup from the device
  `Download` directory before exporting a new snapshot.
- Files generated on test devices must be created only under `/data/local/tmp`
  (including screenshots, recordings, logs, traces, and snapshot exports).
  Never generate files in `/sdcard`, `Download`, or any other device directory.

For docs-only changes, use `git diff --check`; no Gradle build is needed. For source
changes, run the narrowest command that covers the touched files plus
`spotlessCheck` when practical; use `spotlessApply` only to fix formatting.
For resource, manifest, packaging, R8, flavor,
or release behavior changes, run the matching assemble/minify task.
For adapters, view-state mapping, menus, navigation, visible strings, or
performance-sensitive changes, include a focused AndroMeld smoke on an affected
complex real-app flow when a device is available.
Use meaningful regression checks for changed behavior; avoid tests that merely
repeat the implementation. Once relevant checks pass, broaden or repeat them
only for new changes, failures, or unresolved concerns.

## Build facts

- Java toolchain: 25.
- SDK levels are configured in `build-logic/src/main/kotlin/Projects.kt`
  (`compileSdk = 37`, `targetSdk = 37`, `minSdk = 26`).
- `foss` is the default flavor. `market` adds Google/Firebase integrations.
- Put JVM tests under `app/src/test` and device tests under
  `app/src/androidTest`. CI runs FOSS JVM tests with coverage using
  `./gradlew -PunitCoverage :app:createFossDebugUnitTestCoverageReport`.
- Version name/code come from `baseVersionName` plus git state in
  `build-logic/src/main/kotlin/Projects.kt`; build from a real git checkout.
- CI runs workflow-script tests, `spotlessCheck`, and separate
  `assembleFossRelease`/`assembleMarketRelease` builds.

## Module boundaries

- `:app` is the Android application. Put product behavior here.
- `:compat` owns in-repo compatibility shims, shaded/stubbed third-party API
  surfaces, and source-level workarounds that must keep their original package
  names. Do not put product behavior here.
- `:hidden-api` is compile-only hidden platform API stubs and Rikka Refine
  annotations. Never put runtime app logic here.
- `:macrobenchmark` owns Jetpack Macrobenchmark tests for release-like app
  performance checks. Keep scenarios focused on stable, high-value user flows.
- `build-logic/` owns shared Gradle conventions and custom plugins.

Important `:app` boundaries:

- Home navigation chrome renders `HomeNavigationState`. Let ViewPager2 own
  page restoration and RESUMED activation, and the settings child back stack
  own subpages. Do not dispatch synthetic visibility or use pager fragment tags.
  Keep list sync in `AppListSyncCoordinator`, page state in page ViewModels,
  and adapter commits, search widgets and animations scoped to the view.

- User-facing flows live in focused `domain/<product>/` vertical slices. Keep
  presentation state, UI, models, use cases, and repository contracts with the
  owning product; do not recreate the removed `features/*` structure.
- `domain/*` owns product policy and repository contracts. Matching `data/*`
  packages adapt Android APIs, persistence, and remote sources.
- `domain/app/` owns app-list use cases and repository/factory interfaces.
  Keep package-list synchronization rules here instead of in UI controllers.
  Put feature-specific app-domain use cases and display models in focused
  subpackages instead of growing the root package by default.
- `domain/statistics/` owns statistics/reference computation rules. Keep
  package scanning, package-info lookups, and rule-matching loops out of
  fragments, ViewModels, and chart data sources. Model built-in and external
  charts through the same definition catalog; built-ins use drawable icon
  keys, while external rule icons use validated SVG files.
- `domain/snapshot/` owns snapshot models, archive, capture, and diff seams;
  keep package-to-snapshot conversion and diff rules out of UI controllers and
  services.
- `domain/app/detail/insight/` owns the bounded generic interpreter for remote
  SDK details. Keep SDK-specific UUIDs, archive paths, prefixes, artifact
  coordinates, and fingerprint data in LibChecker-Rules rather than hardcoding
  them in the client. Fetch fingerprint indexes by stable paths and match them
  locally; never put locally captured fingerprints in request URLs or logs.
- `ui/base/` owns shared screen/controller behavior; `view/app/` owns reusable
  rendering widgets. Reuse `BaseListControllerFragment`, `ListScreenChrome`,
  `BaseBottomSheetViewDialogFragment`, `BottomSheetScaffoldView`,
  `BindOnlyAdapter`, and `addSpacingDecoration` before adding screen-local
  equivalents.
- Shared views own rendering, accessibility metadata, and animation only. Pass
  prepared domain/display data in; do not import `data/*` from views.
- `compat/` wraps platform/API-level differences. Check here before adding new
  SDK-version branches.
- `PackageUtils`, `PackageManagerCompat`, and `PackageInfoExtensions` own basic
  package-manager queries and package properties. Feature detection belongs in
  `domain/app/feature/` and `domain/app/buildmetadata/`; display formatting belongs
  in `domain/app/model/PackageInfoFormatter`. Keep archive, signature, DEX, and
  native-library analysis in `utils/apk`, `utils/dex`, and `utils/elf`; reuse these
  and `utils/manifest` before adding another parser. Preserve shared ZIP scans.
- Use `KotlinComposeEvidenceReader` across list, detail, statistics and export
  where applicable. The caller closes borrowed ZIP handles. Keep incomplete
  reads distinct from negative evidence and propagate cancellation.
  `CURRENT_FEATURE_SCAN` is a persistence marker. When changing detection
  policy, account for historical masks and restored databases in app-list sync.
- `database/` owns Room entities, DAO, repository, migrations, schemas, and
  backup helpers.
- `app/src/foss/` and `app/src/market/` are flavor source sets. Keep matching
  APIs when touching flavor delegates.
- `app/src/main/res/values/strings.xml` is for user-facing strings.
  `values/untranslatable.xml` is only for strings that should not go through
  Crowdin.

## Style and naming

- Follow `.editorconfig`: UTF-8, 2-space indentation, final newline, no trailing
  whitespace.
- Kotlin and `.gradle.kts` formatting is enforced by Spotless/ktlint.
- Kotlin trailing commas are disabled.
- Keep dependency versions in `gradle/libs.versions.toml`; wire them through
  catalog aliases.
- Repositories are centralized in `settings.gradle.kts`; do not add module-level
  repositories.
- Prefer Kotlin for app code. Keep Java in existing Java-heavy parser/stub areas.
- Use XML layouts and ViewBinding, not Jetpack Compose UI.
- Activities/fragments should follow existing `BaseActivity<VB>`,
  `BaseFragment<VB>`, and `IBinding` patterns.
- Dependency injection uses Koin. Put app-wide bindings in `di/AppModule.kt`;
  inject ViewModels through Koin instead of default-constructing repositories,
  use cases, or platform adapters inside ViewModels.
- Use `Timber` instead of Android `Log`.
- Follow existing resource prefixes such as `activity_*`, `fragment_*`,
  `item_*`, `layout_*`, `ic_*`, and `bg_*`.

## Data, UI, and release constraints

- Keep the detail back stack bounded when users follow references from one app
  to another. Reuse the `singleTask` detail host and keep only lightweight
  return locations. Display bundle members in place with one return to their parent.
- Scope target-specific work to `DetailAnalysisSession`. Reattach on configuration
  changes and keep tab render generations separate from analysis identity.
  Retain imported archives for readers outside the session. Preserve pending
  document exports across view recreation and prune only inactive owned files.
- Keep full-width selectable or hoverable list rows edge-to-edge. Put horizontal
  page spacing in each row's content padding, not item margins or parent-list
  horizontal padding, so selector and hover feedback have no side gaps.
- Prefer flat display/render-state rows and reusable item views over
  one-class-per-row adapter or provider hierarchies.
- Room schema changes require a database version bump, migration or
  auto-migration, and updated `app/schemas/`.
  Run `com.absinthe.libchecker.database.HistoricalMigrationInstrumentedTest`
  after migration changes. It opens each exported schema through the production
  migration chain and checks snapshot queries, comparison, and archive round trips.
- Stage capture batches outside the live database. Publish rows, representative
  apps, retention changes and the selection receipt in one Room transaction.
  Acknowledge the receipt only after persisting the selection. When combining
  locks, acquire `SnapshotWrites`, then `SnapshotDiffCache`, then Room.
  Resolve capture completion from the committed transaction even when the
  service stops. Reuse displayed rows only for the same snapshot revision.
  Stage transfers privately and access document providers outside these locks.
- Keep snapshot archive batches, deduplication, and timestamp updates in one
  Room transaction. Confirm external imports and all database replacements.
  Detect and restore from the same privately staged bytes.
  For whole-database restores, validate and migrate a staged
  copy before closing the live database. Replace the file atomically and restart
  after closing the shared Room instance, including when replacement fails.
- UI controllers should not call `Repositories.lcRepository` directly for new
  or refactored paths; route persistence through ViewModels and domain use
  cases/repositories.
- Avoid package-manager, archive, or freeze-state lookups in UI controllers or
  RecyclerView/view binding; precompute through ViewModels/use cases on a
  background thread.
- Avoid broad `PackageInfo` flag combinations for huge apps; prefer focused
  lookups that keep Binder payloads below transaction limits.
- Heavy package scanning, zip reads, DEX parsing, ELF parsing, database writes,
  and network calls must run off the main thread.
- Publish client support for a new SDK-details schema, reader, or capture type
  before publishing remote definitions that use it; older clients safely reject
  unknown definitions but cannot display their details.
- Package analysis must keep working for installed apps, APK, split APK, APKS,
  XAPK, HAP, missing icons/labels, corrupted archives, and OEM/API differences.
  For Kotlin and Compose evidence, visit the base first, then validated splits
  in stable path order. Imported archives use only declared members. Prefer
  stronger Kotlin version sources and keep the first match at equal strength.
- Prefer `FileProvider` for sharing/exporting app files. Any legacy `file://`
  exposure must stay narrowly scoped and idempotent; new paths should not
  expand it.
- The only bundled rule database and metadata live in the rules AAR, initialized
  by `LCRules.init(Context)`. Do not add App database assets or an updater that
  recreates them. App Store manages downloaded current/previous data only.
  Android rule packages contain only `rules.db` and `metadata.json`; only
  v5 current/previous/bundled data participates in selection. Never restore v4
  database fallback or use old numeric markers as the active version. Keep
  descriptions on the selected cloud JSON source and library icons in Bundle
  drawable/IconResMap; independent chart SVG support is separate. New Android
  icons require a Bundle resource release and App dependency update.
- Keep `foss` free of market-only Google/Firebase behavior.
- Review manifests carefully when changing exported activities, deep links,
  FileProvider, Shizuku provider authorities, package visibility, foreground
  services, or sensitive permissions.
- When moving UI component packages, update manifest entries, direct intent
  refs, layout `tools:context`, and split/window embedding configs together.
- Update keep rules when adding reflection, generated binding entry points,
  JavaScript interfaces, Parcelable creators, or hidden/private API access.

## Build and device environment

- Use existing Gradle and Android homes. If validation is blocked by environment
  permissions, follow the runtime approval flow; do not change cache locations
  to bypass it. Any authorized temporary home must use a writable path for the
  current OS, with `ANDROID_USER_HOME` and the debug keystore kept stable across
  installs.
- Keep `TYPESAFE_PROJECT_ACCESSORS` while `app/build.gradle.kts` uses
  `projects.hiddenApi`; trace warnings to their owner before changing build
  configuration.
- For R8 rule validation, inspect generated
  `app/build/outputs/mapping/*/configuration.txt` and `mapping.txt`.
  R8 validation alone does not prove release signing or packaging succeeds.
  Local market release/minify checks must exclude
  `:app:uploadCrashlyticsMappingFileMarketRelease`; the existing task graph
  otherwise executes a mapping upload. See `docs/rules-data.md`.
- Ensure device freezer/background-management settings allow instrumentation
  packages to run during macrobenchmarks.

## NEVER

- Never revert or overwrite user changes, and never commit generated build
  output (`.gradle/`, `.kotlin/`, `app/build/`, `app/foss/`, or `app/market/`).
- Never hand-update all translated `values-*` resources unless explicitly asked;
  Crowdin handles synchronization.
- Never broaden a narrow bug fix into an unrelated refactor.
- Never use destructive git commands such as `git reset --hard`, `git clean`, or
  checkout-based reverts unless the user explicitly requests them.

## Working context

- Use the sections above for the affected area; no full repository survey or
  fixed reading sequence is required for every change.
- For refactors, keep package moves mechanical and separate from behavior;
  avoid thin pass-through types and generated/build-output churn.
- Keep agent instructions limited to durable project constraints and commands.
  Replace stale or duplicate guidance instead of accumulating task history.
