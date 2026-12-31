# Android application

- `:app` is the Android application. Put product behavior here.

Read the sections relevant to the change. For managed emulators, screenshot baselines, restore checks and coverage, use [CI and test guidance](../.github/AGENTS.md). For release or R8 checks, use [build guidance](../build-logic/AGENTS.md).

## Local checks

- Fast Kotlin compile: `./gradlew :app:compileFossDebugKotlin`
- Architecture checks: run `./gradlew :app:checkArchitectureBoundaries :app:testFossDebugUnitTest --tests '*architecture.*' --tests '*RuleBundleStoreTest'`.
  Gradle checks production variant graphs and Rules asset ownership. JVM tests
  inspect compiled App dependencies and reject new violations and stale entries
  in `ArchitectureLegacyBaseline.kt`. Remove each entry when its dependency is resolved.
  Keep installation markers behind app-list synchronization. Keep the required test
  names in `.github/scripts/unit_coverage.py` aligned when renaming checks.
- JVM tests: `./gradlew :app:testFossDebugUnitTest`
  Add `--tests '<fully-qualified-test-class>'` for a focused run.
- Build a runnable debug APK: `./gradlew :app:assembleFossDebug`
- Install the default debug flavor on a connected device:
  `./gradlew :app:installFossDebug`
- App instrumented test:
  `ANDROID_SERIAL=<serial> ./gradlew :app:connectedFossDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=<TestClass#method>`

- Put JVM tests under `app/src/test` and device tests under
  `app/src/androidTest`.
- Instrumentation tests must not depend on execution order. Copy shared
  framework and repository objects, including mutable nested fields, before
  changing them for a fixture. Restore global overrides in `finally`.
- After updating the Debug APK in place, let Home synchronize the application
  list before checking scanned permission references to the Debug app itself.
  Follow the search and reference sequence in `.github/scripts/database_restore.py`.
  A stale install revision is intentionally excluded from the scan.
- For asynchronous UI tests, wait for the expected state or register for the
  event before triggering it. Use `awaitUiState` or `ActivityScenario.awaitActivity`
  for bounded main-thread checks, especially while animations keep the message
  queue busy. Do not rely on fixed sleeps.
- Run HomeImeNavigationInstrumentedTest with a full-height docked keyboard.
  A mirror IME can stay below the existing list padding throughout the animation.
  Restore the original input method after testing.

## Architecture

- Key library references by type and name. Resolve native evidence against the
  selected AnalysisSource, including only its eligible splits. Never substitute
  an installed package for an archive or preview with the same package name.
- Reuse ArtifactRevision for file-backed analysis caches. Check the revision
  before publishing and leave incomplete reads eligible for retry.
  Propagate incomplete reads through derived caches, including detail chips.
  Cache extracted native library results only when their files are versioned too.
- Home pages share host contracts and list gestures through `ui/home/`. For APK, .lcapps, snapshot archive and
  database document exports, finish private preparation before opening the picked URI.
  Check cancellation at that boundary, then complete the copy and provider close.

- User-facing flows live in focused `domain/<product>/` vertical slices. Keep
  presentation state, UI, models, use cases, and repository contracts with the
  owning product; do not recreate the removed `features/*` structure.
- `domain/*` owns product policy and repository contracts. Matching `data/*`
  packages adapt Android APIs, persistence, and remote sources.
  Architecture tests reject domain dependencies on data implementations and
  UI dependencies in use cases and APK, DEX, and ELF readers.
- Rule lookups in domain flows go through `domain.rules.RuleCatalog`; do not
  import `database.RulesRepository` from `domain`. Use `RuleInfo` across features.
  Convert Bundle rules to `RuleInfo` in `compat/BundleRule.kt`.
- UI controllers must not switch to `Dispatchers.IO`; keep suspend entry points
  main-safe and move IO into use cases or repositories.
- `domain/app/` owns app-list use cases and repository/factory interfaces.
  Keep package-list synchronization rules here instead of in UI controllers.
  Put feature-specific app-domain use cases and display models in focused
  subpackages instead of growing the root package by default.
- Use `AppListEntry` for list filters, snapshots, view state and adapters.
  Room rows implement it directly. Keep package lookups in the per-generation
  `AppListPackages` snapshot and resolve ABI drawables in the Android view.
  Preserve installation identity when reusing icons, including same-version
  replacements. Only the overlay detail sheet needs the app row parcel.
- `:analysis` owns statistic definitions, staged conditions, grouping, SDK
  definition validation, binary headers, rule policy and reference membership.
  `:shared` owns the portable ViewModels, chart presentation, SDK lookup,
  detail session lifetime and snapshot comparison workflow. Keep the original
  domain packages across modules. Supply platform inputs from App through
  Koin, including package and alignment readers, labels, trace hooks, icon
  mapping, APK probes, file and network access.
- `domain/statistics/` owns statistics/reference orchestration. Keep
  package scanning, package-info lookups, and rule-matching loops out of
  fragments, ViewModels, and chart data sources. Model built-in and external
  charts through the same definition catalog; built-ins use drawable icon
  keys, while external rule icons use validated SVG files.
  Preserve unknown evidence through negation and chart grouping. Feature chart
  refreshes must compare actual inputs, not just a hash of the feature masks.
- ARCH-017 guards domain `*UiState`, home navigation, settings, application
  list, reference, chart and SDK insight presentation boundaries. List and
  treemap share `ReferenceRow` results. Navigate by reference name, label, type and package
  names. Resolve drawable IDs on Android and prepare app icon previews only
  for package and shared UID groups, never during view binding.
- Keep Retrofit declarations and response handling in the `api` implementation.
  Inject plain `api.request` contracts into repositories. Keep retries and mirror
  selection in repositories, propagate cancellation, and enforce response limits
  before buffering JSON or consuming streamed SDK documents.
- Dependency injection uses Koin. Put app-wide bindings in `di/AppModule.kt`;
  inject ViewModels through Koin instead of default-constructing repositories,
  use cases, or platform adapters inside ViewModels.
- Preferences belong to their owning settings or data repositories; keep runtime
  request state with the responsible repository and inject stateful formatters.
  Do not reintroduce a general-purpose global settings container. Appearance and
  rule-language page writes go through ViewModels and persisted preference
  observations, without page-to-host refresh callbacks.
- Use `Timber` instead of Android `Log`.
- UI controllers should not call `Repositories.lcRepository` directly for new
  or refactored paths; route persistence through ViewModels and domain use
  cases/repositories.
- Avoid package-manager, archive, or freeze-state lookups in UI controllers or
  RecyclerView/view binding; precompute through ViewModels/use cases on a
  background thread.
- Avoid broad `PackageInfo` flag combinations for huge apps; prefer focused
  lookups that keep Binder payloads below transaction limits.
- Publish installed app lists and maps together. Serialize package changes with
  full refreshes, and let ordinary readers use the last complete collection.
- Heavy package scanning, zip reads, DEX parsing, ELF parsing, database writes,
  and network calls must run off the main thread.

## Navigation and views

- Keep cross-feature detail and reference launches in `ui/navigation/`. Preserve
  the reference origin when routing between the two single-task screens.

- Home navigation chrome renders `HomeNavigationState`. Let ViewPager2 own
  page restoration and RESUMED activation, and the settings child back stack
  own subpages. Do not dispatch synthetic visibility or use pager fragment tags.
  Keep list sync in `AppListSyncCoordinator`, page state in page ViewModels,
  and adapter commits, search widgets and animations scoped to the view.
  Keep menu IDs, launch actions, pager positions and title resources in
  `HomeNavigationBindings.kt`. Restore legacy saved page indices independently
  of current UI ordering. Settings use persisted mode and language values,
  with Android locale, permission and document APIs at the platform boundary.
- `ui/base/` owns shared screen/controller behavior; `view/app/` owns reusable
  rendering widgets. Reuse `BaseListControllerFragment`, `ListScreenChrome`,
  `BaseBottomSheetViewDialogFragment`, `BottomSheetScaffoldView`,
  `BindOnlyAdapter`, and `addSpacingDecoration` before adding screen-local
  equivalents.
- Shared views own rendering, accessibility metadata, and animation only. Pass
  prepared domain/display data in; do not import `data/*` from views.
- Use XML layouts and ViewBinding, not Jetpack Compose UI.
- Keep visible copy brief. Prefer familiar icons, progress indicators and
  control states over explanatory text. Preserve accessible labels, recovery
  actions and the consequences of destructive operations.
- Activities/fragments should follow existing `BaseActivity<VB>`,
  `BaseFragment<VB>`, and `IBinding` patterns.
- Keep the detail back stack bounded when users follow references from one app
  to another. Reuse the `singleTask` detail host and keep only lightweight
  return locations. Display bundle members in place with one return to their parent.
- Scope target-specific work to `DetailAnalysisSession`. Reattach on configuration
  changes and keep tab render generations separate from analysis identity.
  `AndroidDetailTargets` acquires installed, archive and preview inputs.
  Keep PackageInfo and cache files out of shared ready states. Bind SDK
  probes to the active session, including same-package reloads.
  Revalidate the installed revision after a stop. When it changes, close or
  rebind target-specific dialogs and restore toolbar actions from current state.
  Retain imported archives for readers outside the session. Preserve pending
  document exports across view recreation and prune only inactive owned files.
- Keep full-width selectable or hoverable list rows edge-to-edge. Put horizontal
  page spacing in each row's content padding, not item margins or parent-list
  horizontal padding, so selector and hover feedback have no side gaps.
- Prefer flat display/render-state rows and reusable item views over
  one-class-per-row adapter or provider hierarchies.
- When moving UI component packages, update manifest entries, direct intent
  refs, layout `tools:context`, and split/window embedding configs together.

## Package analysis

- `compat/` wraps platform/API-level differences. Check here before adding new
  SDK-version branches.
- `PackageUtils`, `PackageManagerCompat`, and `PackageInfoExtensions` own basic
  package-manager queries and package properties. Shared feature detection lives
  in `:analysis` under `domain/app/feature/` and `domain/app/buildmetadata/`.
  App supplies PackageInfo, ArtifactRevision, borrowed ZIP handles and bounded
  DEX readers through AnalysisSource and ZipBuildInput. Format display values
  in `domain/app/model/PackageInfoFormatter`. Keep archive, signature, DEX, and
  native-library analysis in `utils/apk`, `utils/dex`, and `utils/elf`; reuse these
  and `utils/manifest` before adding another parser. Preserve shared ZIP scans.
- Use `KotlinComposeEvidenceReader` across list, detail, statistics and export
  where applicable. The caller closes borrowed ZIP handles. Keep incomplete
  reads distinct from negative evidence and propagate cancellation.
  `CURRENT_FEATURE_SCAN` is a persistence marker. When changing detection
  policy, account for historical masks and restored databases in app-list sync.
- Package analysis must keep working for installed apps, APK, split APK, APKS,
  XAPK, missing icons/labels, corrupted archives, and OEM/API differences.
  For Kotlin and Compose evidence, visit the base first, then validated splits
  in stable path order. Imported archives use only declared members. Prefer
  stronger Kotlin version sources and keep the first match at equal strength.
- Import local packages through `PrepareApkAnalysisPackageUseCase`. Release the
  owned import after its last use, including cancellation and failure. Shared
  split directories are managed by `ApkArchiveStager`; page teardown must never
  delete a shared cache root.

## Snapshots and Room

- `:snapshot` owns portable records, archive and JSON codecs, statistics
  validation, comparison plans and candidate selection. App `domain/snapshot/`
  owns capture, selection, revision checks and comparison execution.
  Read history through `SnapshotComparisonSource` in comparison and timeline
  presenters. Keep URI decoding, package lookups, bitmaps, resource IDs and
  text spans in Android adapters. Reuse prepared archives across history
  refreshes because document grants can expire.
- Use the selective APK directory reader only for PackageManager-owned sources.
  External archives and unsupported directory layouts use the compatible ZIP reader.
  Keep partial reads retryable and compare complete rows when changing snapshot scans.
  A failed component read is neither a removal nor an unchanged comparison.
  Never replace or prune history with incomplete captures. Report the blocking
  reason and how to append safely without changing the user's retention settings.
- `database/` owns Room entities, DAO, repository, migrations, schemas, and
  backup helpers.
- Database backup engines use application context and suspend file operations;
  keep Activity Result launchers in the page and operation state in its ViewModel.
  Never pass activity-owned backup helpers or result callbacks into retained work.
  Once an approved database replacement starts, finish its transaction and refresh
  even if the initiating page is destroyed.
- Room schema changes require a database version bump, migration or
  auto-migration, and updated `app/schemas/`.
  Run `com.absinthe.libchecker.database.HistoricalMigrationInstrumentedTest`
  after migration changes. It opens each exported schema through the production
  migration chain and checks snapshot queries, comparison, and archive round trips.
- Stage capture batches outside the live database. Publish rows, representative
  apps, retention changes and the selection receipt in one Room transaction.
  Acknowledge the receipt only after persisting the selection. When combining
  locks, acquire `SnapshotWrites`, then `SnapshotDiffCache`, then Room.
  Use `SnapshotDiffCache.mutateInputs` for writes to history or tracking so
  historical and live comparisons can compute outside the lock and reject stale results.
  Keep cache-only maintenance under `SnapshotDiffCache.exclusive`.
  Use `SnapshotWrites.prune` for standalone deletion and retention changes.
  During capture, prune inside the publication transaction using the locks
  already held. Reacquiring these non-reentrant locks would deadlock.
  Resolve capture completion from the committed transaction even when the
  service stops. Reuse displayed rows only for the same snapshot revision.
  Stage transfers privately and access document providers outside these locks.
- Keep snapshot archive batches, deduplication, and timestamp updates in one
  Room transaction. Confirm external imports and all database replacements.
  Detect and restore from the same privately staged bytes.
  For whole-database restores, validate and migrate that same private file
  before acquiring snapshot locks. Replace business data in one live Room
  transaction, then refresh app, tracking and selection state independently.
  Keep the shared database and its observers usable on both success and failure.
- For snapshot checks, prefer importing an existing backup from the device
  `Download` directory before exporting a new snapshot.

## Rules and SDK details

- Fetch official rule files through `ApiUrls.rulesSources` and the shared
  `SourceRace`. Keep the GitHub Contents API last to conserve quota. Validate
  versioned manifests before choosing a winner. Race archives only to the
  first byte, then check size and digest before publication. Use stable URLs
  for HTTP revalidation. Only the official GitHub API may receive credentials
  and its responses must stay out of the shared HTTP cache.
- Invalidate rule-derived results from the active catalog version and language.
  A downloaded manifest alone does not establish which database is serving
  queries. Reference scans retain package membership independently of rule
  matches. Keep full PackageInfo batches scoped to the scan.

- App `domain/app/detail/insight/` runs validated SDK probes on selected package
  sources and supplies locale fallback keys to the shared resolver. Keep
  SDK-specific UUIDs, archive paths, prefixes, artifact coordinates, and
  fingerprint data in LibChecker-Rules. Fetch fingerprint indexes by stable
  paths and match them locally. Never put locally captured fingerprints in
  request URLs or logs.
- Publish client support for a new SDK-details schema, reader, or capture type
  before publishing remote definitions that use it; older clients safely reject
  unknown definitions but cannot display their details.
- The only bundled rule database and metadata live in the rules AAR, initialized
  by `LCRules.init(Context)`. Do not add App database assets or an updater that
  recreates them. App Store manages downloaded current/previous data only.
  Android rule packages contain only `rules.db` and `metadata.json`; only
  v5 current/previous/bundled data participates in selection. Never restore v4
  database fallback or use old numeric markers as the active version. Keep
  descriptions on the selected cloud JSON source and library icons in Bundle
  drawable/IconResMap; independent chart SVG support is separate. New Android
  icons require a Bundle resource release and App dependency update.

## Flavors, resources and Android integration

- `app/src/foss/` and `app/src/market/` are flavor source sets. Keep matching
  APIs when touching flavor delegates.
- `app/src/main/res/values/strings.xml` is for user-facing strings.
  `values/untranslatable.xml` is only for strings that should not go through
  Crowdin.
- Follow existing resource prefixes such as `activity_*`, `fragment_*`,
  `item_*`, `layout_*`, `ic_*`, and `bg_*`.
- Never hand-update all translated `values-*` resources unless explicitly asked;
  Crowdin handles synchronization.
- Prefer `FileProvider` for sharing/exporting app files. Any legacy `file://`
  exposure must stay narrowly scoped and idempotent; new paths should not
  expand it.
- Keep `foss` free of market-only Google/Firebase behavior.
- Review manifests carefully when changing exported activities, deep links,
  FileProvider, Shizuku provider authorities, package visibility, foreground
  services, or sensitive permissions.
- Update keep rules when adding reflection, generated binding entry points,
  JavaScript interfaces, Parcelable creators, or hidden/private API access.
