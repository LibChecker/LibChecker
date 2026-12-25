# Macrobenchmark

- `:macrobenchmark` owns Jetpack Macrobenchmark tests for release-like app
  performance checks. Keep scenarios focused on stable, high-value user flows.
- Ensure device freezer/background-management settings allow instrumentation
  packages to run during macrobenchmarks.

## Device runs

Use the [performance workflow](../performance/README.md) for persistent
per-scenario comparisons. Import existing Jetpack JSON or legacy
`complete.json` reports with their original context. The consecutive-run
script below remains available for ad hoc suite comparisons. Never infer
the original Git revision or workload from the current checkout.

- Jetpack Macrobenchmark targeted smoke:
  `ANDROID_SERIAL=<serial> ./gradlew :macrobenchmark:connectedFossBenchmarkAndroidTest --no-configuration-cache`
  Add `-Pandroid.testInstrumentationRunnerArguments.class=<BenchmarkClass#method>`
  to run one startup, app-list, or detail scenario.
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
