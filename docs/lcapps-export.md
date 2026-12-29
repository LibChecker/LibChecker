# Installed-app export

The SAF picker can return an existing document when the user confirms
replacement. Treat every returned URI as user-owned. Build the complete archive
in private cache and check cancellation before opening the destination with
`wt`. Once the provider can truncate the file, finish copying even if cancelled.
A successful provider close commits the export. Only delete the private copy.

A failed or cancelled export can leave an empty picker-created document. SAF
cannot guarantee atomic replacement across providers. Transfer errors and
process death can leave a partial destination. Tell the user to check it.

## Encoding boundary

The `:analysis` library writes Markdown and plain text from read-only
`AppListExportItem` values. Android supplies ABI labels and the localized
timestamp used in the header and suggested text filenames. The archive name
uses local time with US digits; timestamps inside `apps.json` are UTC with
three fractional digits. The shared writers borrow their Okio sink: the caller
emits pending bytes before closing a ZIP entry or the destination stream.

## Archive contract

- Write PNG entries first, then a UTF-8 report array in `apps.json`. Keep one ZIP
  writer and preserve repository input order with a bounded window of concurrent
  reports. Schedule one worker per 64 MiB of maximum Java heap, clamped to
  1–8 workers. This limits outstanding results, not individual allocations.
- Kotlin and R8 metadata readers share a process-wide budget for full DEX
  buffers. Reserve the declared uncompressed size through the end of the
  visitor. The budget is one eighth of the maximum Java heap, capped at
  64 MiB. A supported entry larger than the budget runs alone. The existing
  64 MiB per-entry limit still applies. Streaming probes use their own small
  buffers. Decoded objects, other app allocations and garbage awaiting
  collection can make the process heap substantially larger.
- Associate icons by input index. Store the actual entry path, uncompressed
  length, PNG MIME type and empty data URI. Omit unavailable icons. Readers
  should prefer explicit paths because missing images break positional matching.
- Preserve string version codes and SDK levels, numeric byte counts, omitted
  nullable fields, empty arrays and localized unknown values. The WebUI adds
  SDK annotations when opening reports. Keep its empty summary fields.
- Keep evidence interpretation separate from the wire projection in
  `ExportBuildFeatures.kt`. Detection can succeed without a version. Aggregate Kotlin and Compose
  evidence over validated splits and mark incomplete reads as partial.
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

Run `:analysis:test`, `LcAppsSerializationTest`, `ExportComponentReaderTest`, `ExportBuildFeaturesTest`, `ExportDocumentTest`
and the device suite `com.absinthe.libchecker.domain.app.list.export.LcAppsExportInstrumentedTest`.
For reader changes, also import both the fixture and fresh output through
`packages/apk-webui/src/app/lcapps-reader.js` in tgbot. Check missing icons
separately: readers may reuse a single image or fall back to entry order.
Verify the actual icon paths and omissions in the JSON, not just rendered images.

The device method `exportedEvidenceMatchesListDetailAndStatistics` compares
serialized build fields with a fresh list scan, detail features and the Kotlin
statistics repository. It defaults to LibChecker. Pass
`-Pandroid.testInstrumentationRunnerArguments.exportPackage=<installed-package>`
to repeat with a Compose app. Use the same installed version throughout the run.
The exporter reuses normalized component names from focused queries and requests
instrumentation only when Kotlin inference needs hints. Read failures and scan
limits contribute to the partial result without adding fields to the archive.

## Device measurements

Run individual methods of
`com.absinthe.libchecker.domain.app.list.export.AnalysisMeasurementTest`
with the instrumentation runner. Read the `measurement` status bundles in
`am instrument -w -r` output.

- For `#scan`, set `-e scanPackages package.one,package.two`. Each APK is
  opened independently four times. Compare warm medians after the first run.
  Counts cover archive enumeration and bytes returned by stream reads in the
  Kotlin/Compose usage reader. Timings include opening and closing the ZIP.
- For `#concurrentDex`, set `-e dexPackage package.one`. Eight readers scan
  the same installed base APK and check that annotation counts agree.
  `visitorBytes` measures the largest sum of DEX buffer sizes observed inside
  concurrent visitors. It excludes buffers still being filled.
- For `#export`, set `-e exportCount 100` and optionally
  `-e exportSamples package.one,package.two`. The workload cycles through
  installed packages (default: LibChecker), writes a private archive, checks
  its report count and package order and removes it. Compare the same app builds on the same
  device. Repeated packages model report volume, not package diversity.
  Heap is sampled Java heap usage every 20 ms, excluding native allocations.
  Timing excludes SAF transfer and validation.

The scan and export probes report `allocated`, the change in ART's process-wide allocated
byte counter. Compare repeated runs with identical installed inputs. Runtime
accounting can update in batches and includes background work. This cumulative
allocation volume is independent of the sampled peak heap.
