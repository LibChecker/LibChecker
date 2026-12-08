# Installed-app export

Settings creates a new SAF document for each export. Only pass a freshly created
URI to `exportCreatedDocument`. Failure or cancellation before the provider
stream closes triggers best-effort deletion. A successful close commits the
document even if cancellation races delivery of the result. Process death and
providers that refuse deletion can leave incomplete files.

## Archive contract

- Write PNG entries first, then a UTF-8 report array in `apps.json`. Keep one ZIP
  writer and preserve repository input order across concurrent batches.
- Associate icons by input index. Store the actual entry path, uncompressed
  length, PNG MIME type and empty data URI. Omit unavailable icons. Readers
  should prefer explicit paths because missing images break positional matching.
- Preserve string version codes and SDK levels, numeric byte counts, omitted
  nullable fields, empty arrays and localized unknown values. The WebUI adds
  SDK annotations when opening reports. Keep its empty summary fields.
- Keep evidence interpretation separate from the wire projection in
  `ExportBuildFeatures.kt`. Detection can succeed without a version.
- Query components by type, retry without metadata, then try the base archive.
  Archive fallback may omit split declarations. Merge manifest actions by type
  and fully qualified class name. Report partial coverage to the user without
  adding diagnostic fields to the archive.

## Compatibility checks

The fixture `app/src/test/resources/lcapps/legacy-2806dcf6.lcapps` uses synthetic
reports serialized by the hand-written JSON writer from commit `2806dcf6`,
packed with the current ZIP writer. It contains 17 reports and one small PNG.
Compare parsed reports and exact integer tokens, entry order and icon bytes.
ZIP timestamps and compression output may differ.

Run `LcAppsSerializationTest`, `ExportComponentReaderTest`, `ExportBuildFeaturesTest`, `ExportDocumentTest`
and the device suite `com.absinthe.libchecker.domain.app.list.export.LcAppsExportInstrumentedTest`.
For reader changes, also import both the fixture and fresh output through
`packages/apk-webui/src/app/lcapps-reader.js` in tgbot. Check missing icons
separately because historical readers may reuse the only available image.

The device method `exportedEvidenceMatchesListDetailAndStatistics` compares
serialized build fields with a fresh list scan, detail features and the Kotlin
statistics repository. It defaults to LibChecker. Pass
`-Pandroid.testInstrumentationRunnerArguments.exportPackage=<installed-package>`
to repeat with a Compose app. Use the same installed version throughout the run.
The exporter reuses normalized component names from focused queries and requests
instrumentation only when Kotlin inference needs hints. Read failures and scan
limits contribute to the partial result without adding fields to the archive.
