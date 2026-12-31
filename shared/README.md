# Shared presentation and workflows

This Kotlin Multiplatform library depends on `:analysis` and `:snapshot`.
All three target JVM, Linux x64, macOS arm64 and Windows x64. The Android
host consumes their JVM variants. Keep packages organized by domain and keep Views,
resources, Room, platform APIs, DI bindings and transport implementations
in `:app`. AndroidX Lifecycle and SavedStateHandle supply portable ViewModel
APIs. Preserve destination names, legacy page indices, option bits and saved
search keys across host recreation.

- Home, settings, app list, reference statistics, charts, SDK insights,
  snapshot comparison and tracking publish state to the host. The host owns
  the package inventory and active reference index. Appearance and search
  updates reuse results. A fresh result has a distinct identity even if every
  row compares equal.
- App list rows reuse the read-only inventory. `ConcurrentRows` keeps
  per-package claims atomic across background and viewport reads. The JVM
  uses ConcurrentHashMap; Native locks map access and snapshots iterators.
  Keep icon work scoped to the current render generation.
- Chart presentation resolves labels per request. The host maps palette and
  symbol keys to resources. SDK lookups fetch only validated fixed paths
  and match local evidence without sending fingerprints.
- App supplies component and native library evidence, localized rule labels
  and ELF export readers. Keep SDK inference and grouping here. Confirmed
  rule hits can be anchors, inferred rows cannot. Preserve competing owners
  and incomplete reads. Group only the filtered rows for display.
- `LibStringItemDisplay` is the common row contract. Android supplies the
  resource preview and static library implementations. Keep drawable and
  package lookups out of shared models.
- `DetailAnalysisSession` owns one target. Reattachment requires the same
  kind and source. Reloads need distinct IDs. An archive can move to a bundle
  parent while existing readers keep their own leases. Reject stale results
  even when a cancelled reader finishes late.
- Keep snapshot ordering and comparison algorithms in `:snapshot`. The
  comparison workflow reads through `SnapshotComparisonSource` and
  `SnapshotComparisonReader`. Share one `SnapshotDiffCache` lock and input
  revision with the Android database adapters.
- The host can install `SharedDiagnostics.sink` at startup. Use asynchronous
  trace sections for work that can resume on another thread.

Run `./gradlew :shared:test` for the independent JVM suite (alias of `jvmTest`).
Run the metadata and host Native checks in [Verification](../AGENTS.md#verification).
For integration,
run `./gradlew spotlessCheck :app:checkArchitectureBoundaries :analysis:test :snapshot:jvmTest :shared:test :app:testFossDebugUnitTest`.
