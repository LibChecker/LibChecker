# Analysis Kotlin Multiplatform library

Android consumes the JVM variant. The same common code also targets Linux
x64, macOS arm64 and Windows x64. Resolve the matching kapk publications
for all targets, not just the JVM and Android artifacts; see
[build guidance](../build-logic/AGENTS.md#kapk-dependency).

The library owns chart grouping, catalog validation, staged condition
evaluation, SDK insight documents, validation and binary header reading.
It also owns v5 rule models, component and native matching policy, monitor
patterns, reference aggregation, APK selection, build metadata, feature
evidence and app list report encoding. Page orchestration and presentation
belong to [shared](../shared/README.md). Keep the library independent of Android, Room, Rules Bundle, UI and networking.

- `ExportAppListUseCase` writes Markdown and plain text from read-only items.
  Supply the display timestamp, line endings and ABI formatter at the boundary.
- `LcApps.writeReports` writes the UTF-8 array one report at a time. Keep
  omitted nulls, explicit defaults, wire timestamps and paths compatible.
  The caller owns the sink, ZIP entries and icons. See the
  [archive contract](../docs/lcapps-export.md).
- `selectApkMembers` selects a base and eligible splits. Validate untrusted
  members in path order but keep declaration order for Android resources.
  The caller retains the revision of all candidates, including rejected ones.
- `ApkBuildInput` borrows a single archive. Consume entries and kapk DEX views
  within their read scope. Reuse the DEX directory pass for usage detection
  and the Kotlin annotation pass for R8 strings when requested.
- `BuildFeatureScan` consumes the base before validated splits. Keep the first
  version at equal strength. Missing evidence, exhausted scan budgets and
  cancellation have different meanings. Preserve stored flag values and the
  scan marker when changing only the input adapter.

- Match references by type and name. Preserve catalog priority within each
  type, prefer exact matches and use ASCII digit classes in monitor patterns.
- Reference membership belongs to a scan revision. A language or active
  catalog change invalidates hits and misses without dropping membership.
  Retry incomplete lookups and never cache them as confirmed misses.
- The Android app provides installation identity, package evidence, icons,
  database activation and the published Bundle reader. Bind native rule checks
  to the selected source through `NativeRuleEvidence`.
- Chart grouping consumes read-only `AppListEntry` rows. Open one package or
  alignment reader per scan. Preserve empty slices, facet order, multi-ABI
  membership, and the distinction between a missing package and an unaligned
  one. The host supplies package evidence for each reader.
- A missing query result is unknown, even under negation. Resolve cheaper
  evidence first and request each artifact query at most once per evaluation.
- The JVM factory in `JvmReferenceUrl.kt` uses `java.net.URI`. Other hosts
  supply the reference predicate to `ValidateStatisticCatalogUseCase`: require
  valid HTTPS URLs with a host and no user information. Length and whitespace
  checks run in common code before the parser.
- The App bounds JSON before decoding, validates SVG, selects APK members,
  performs IO, resolves labels and displays results. Do not send captured
  fingerprints to remote services. Keep SDK-specific data in LibChecker-Rules.

Run `./gradlew :analysis:test :shared:test :app:testFossDebugUnitTest` from the project root.
`:analysis:test` runs `jvmTest`, including the JVM-only Java pattern and number
decoding comparisons. Also run the metadata and Native checks in
[Verification](../AGENTS.md#verification).
