# Snapshot Kotlin Multiplatform library

The Android host and `:shared` consume the JVM variant. The same sources
target macOS arm64, Linux x64 and Windows x64 with Kotlin/Native. Production code and the Wire
schema live in `commonMain`, and the shared regression suite lives in
`commonTest`.

The module owns the Wire schema, delimited archive codec, stored
JSON formats, DEX and resource statistics validation, and comparison of
individual packages or entire snapshot lists. It also selects representative
apps and aggregates update events into local calendar days. Keep it independent
of Android, Room, Parcelable, application resources and UI models.

## Reading and comparing

- For a decoded archive stream, call `SnapshotArchive.readRecord(source)` until
  clean EOF. Group the resulting `SnapshotRecord` values by `timeStamp` and
  pass the desired two groups to `CompareSnapshotListsUseCase`. The tracked
  package names are supplied separately. The input order matters for duplicates.
- The App uses `readValidated` to map the same validated Wire data directly
  into Room rows. `SnapshotItem` implements the read-only `SnapshotRecord`
  contract, so comparisons do not need to duplicate records or their JSON.
  Only live reads may supply decoded `SnapshotFields` from that same scan.
- Use `SnapshotDiffItem.visitChanges` with a `SnapshotChangeSink` to obtain
  ordered, unformatted details without changing summary counts. Missing or
  unreadable fields are incomplete evidence. A valid empty array is known empty.
- `planSnapshotComparison` orders timestamp pairs chronologically and rejects
  identical timestamps. For a mixed comparison, keep the selected side of
  the archive and request only its package from history. A pair of archives
  keeps its order and requires confirmation for different package names.
- Historical candidates depend on version code and last update time. Live
  candidates also use tracking and the platform's installation predicate.
  Preserve iteration order and last-row wins for duplicate package names.
  Database locks, inventory acquisition and cache publication stay in App.
- `SnapshotContributions.calculate` takes the local date, time zone, palette
  lookup and update readers. Historical intervals use (previous, current].
  Count a package once per day, processing interval matches before live updates
  and merging the first snapshot's full local day last.
- [Shared](../shared/README.md) owns comparison state, the comparison workflow
  and the revision lock shared by scans and writes. App owns package scanning,
  gzip detection, file access, Room transactions, selection persistence and
  localized display and report formatting.

## Compatibility

Wire generates only `protocol.Snapshot` from `src/commonMain/proto/LibChecker.proto`.
Preserve field numbers and types. An uncompressed `.lcss` payload consists of
consecutive varint-length-prefixed messages. Read one record at a time, return
null only at clean EOF and leave the source open. External imports are limited
to 16 MiB per record. Only private capture staging supplies a higher limit to
the raw reader and skips import normalization. Do not regenerate the historical
JavaLite fixture from the new codec.

Keep JSON defaults, omitted nulls, escaping and stable type IDs compatible with
stored rows. Unusable DEX statistics must not invalidate valid resource data,
or vice versa. Preserve the unavailability flags on import.

Malformed UTF-8 must fail with an Okio IOException on every target, leaving
the next record readable. The common test includes the original JavaLite
bytes from `app/src/test/resources/json/history.pb`.

## Verification

- Run `./gradlew :snapshot:compileCommonMainKotlinMetadata :snapshot:jvmTest :app:testFossDebugUnitTest` from the root.
  The existing `:snapshot:test` entry point also runs the JVM suite.
- Run `.\gradlew.bat :snapshot:mingwX64Test` on Windows x64,
  `./gradlew :snapshot:macosArm64Test` on Apple Silicon or
  `./gradlew :snapshot:linuxX64Test` on Linux x64. CI runs the Linux suite.
  Native execution is host-specific. Cross-compilation alone does not
  validate runtime behavior.
