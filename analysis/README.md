# Analysis JVM library

The library owns chart requests, grouping, catalog validation and staged
condition evaluation, plus SDK insight documents, local lookup, display field
selection and binary header reading. It also owns the v5 rule models, component
and native matching policy, monitor pattern matching and reference aggregation. APK member selection,
build metadata, feature evidence and app list report encoding are shared here
too. Keep the library independent of Android, Room, Rules Bundle, UI and networking.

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
- `DetailAnalysisSession` owns the lifetime of one target. Reattachment must
  match the target kind and source. Keep a distinct session ID on reload.
  Archive ownership can move to a bundle parent while reads still hold leases.
  Closing a session must reject results even from non-cancellable work.
- Chart grouping consumes read-only `AppListEntry` rows. Open one package or
  alignment reader per scan. Preserve empty slices, facet order, multi-ABI
  membership, and the distinction between a missing package and an unaligned
  one. Supply labels per request and resolve palette and symbol keys in the UI.
- A missing query result is unknown, even under negation. Resolve cheaper
  evidence first and request each artifact query at most once per evaluation.
- Keep the HTTPS reference parser isolated in `JvmReferenceUrl.kt`. Preserve
  host, user-info and input limits when providing another parser.
- The App bounds JSON before decoding, validates SVG, selects APK members,
  performs IO, resolves labels and displays results. Do not send captured
  fingerprints to remote services. Keep SDK-specific data in LibChecker-Rules.

Run `./gradlew :analysis:test :app:testFossDebugUnitTest` from the project root.
