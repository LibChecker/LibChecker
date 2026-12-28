# JSON compatibility fixtures

Keep these inputs independent of the active serializer. Run
`./gradlew :app:testFossDebugUnitTest --tests '*JsonCompatibilityTest' --tests '*ProtoSnapshotArchiveCodecTest'`.

- `items.json`, `diff.json`, `visit.json` and the delimited `history.pb` record
  were generated from synthetic values with LibChecker 599800f8d. The protobuf
  record includes the legacy DEX and resource JSON strings.
- `rules.json` and `metadata.json` come from LibChecker-Rules rules-data release
  50, manifest and Android v5 ZIP. `chartManifest.json` and the first definition
  in `chart.json` come from v4 chart/cloud/v2 bundle 25.
- `sdk.json` contains the first v4 sdk-details catalog entry. `definition.json`
  is its androidx_activity definition. `detail.json` is the v4 native-libs
  libflutter.so description. `update.json` is LibChecker/assets stable 2955.

The trimmed catalogs test field names and enum values. Their checksums do not
represent the complete network downloads. Keep user backups out of Git.
