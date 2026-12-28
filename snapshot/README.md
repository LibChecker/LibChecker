# Snapshot JVM library

This Kotlin/JVM module owns the snapshot protobuf schema, the record codec
and the matching algorithms for named items, components, sets and keyed stats.
Keep these independent of Android, Room and UI models. The app maps Room rows
to Wire messages, validates stored DEX and resource statistics on import, and
owns gzip detection, staging, transactions and file access.

Wire generates only `protocol.Snapshot` from `src/main/proto/LibChecker.proto`.
Preserve the field numbers and types. An uncompressed `.lcss` payload consists
of consecutive varint-length-prefixed messages. Read one record at a time,
return null only at clean EOF and leave the source open. External imports are
limited to 16 MiB per record. Only private capture staging supplies a higher
limit. Do not regenerate the historical JavaLite fixture from the new codec.

Run from the project root with
`./gradlew :snapshot:test :app:testFossDebugUnitTest`.
