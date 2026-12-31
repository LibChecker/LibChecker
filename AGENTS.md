# LibChecker

## Load instructions by scope

Use this file across the repository. Before editing or validating an area,
read its guide below, including when starting from the repository root.
For cross-module work, load each affected guide. More specific instructions
apply within their directory. All commands use the repository root.

- [app](app/AGENTS.md) — product code, UI, analysis, snapshots, Rules, resources and local app tests.
- [shared](shared/README.md) — KMP page state, ViewModels, workflows and host contracts.
- [snapshot](snapshot/README.md) — KMP snapshot archive, comparison and timeline algorithms.
- [analysis](analysis/README.md) — KMP APK evidence, build metadata, rules and reference aggregation.
- [compat](compat/AGENTS.md) — compatibility shims and shaded APIs.
- [hidden-api](hidden-api/AGENTS.md) — compile-only platform stubs and Refine.
- [build-logic](build-logic/AGENTS.md) — Gradle conventions, SDK and version settings, release builds and R8, including root build changes.
- [.github](.github/AGENTS.md) — workflows, coverage, managed devices, restore and screenshot tests.
- [macrobenchmark](macrobenchmark/AGENTS.md) — benchmark scenarios, recording and comparison scripts.
- [performance](performance/README.md) — persistent local baselines, collectors and comparison reports.

## Task scope and follow-through

- Investigation, review, and explicit planning requests produce findings or a
  plan. Requests to fix, implement, or apply an approved plan authorize that
  work, relevant local builds/tests, and in-place debug updates for requested
  device validation. Finish the implementation, fix failures caused by the
  change, and verify the affected behavior without asking again. If blocked,
  report what remains unverified and why.
- Make reasonable assumptions for reversible implementation details. Ask only
  when missing information materially changes scope or correctness, or an
  action needs authorization not already provided in the current task.
- Follow explicit user instructions over skill guidelines, within runtime
  permissions. If a skill blocks progress, name its file and quote the blocking
  instruction instead of silently adding an approval step.
- Report the result, relevant verification, and remaining blockers concisely.
  Distinguish build/test evidence from device-visible behavior.

## Verification

Use the Gradle wrapper from the repository root. On macOS/Linux use
`./gradlew`; on Windows use `.\gradlew.bat`. CI uses `./gradlew`.
For device commands on PowerShell, set `$env:ANDROID_SERIAL = '<serial>'`
before invoking the wrapper instead of using the POSIX inline assignment.

- Format check: `./gradlew spotlessCheck`
- Apply Kotlin/Gradle formatting: `./gradlew spotlessApply`
- Local market release and minify commands must exclude `:app:uploadCrashlyticsMappingFileMarketRelease`.

For docs-only changes, use `git diff --check`; no Gradle build is needed.
During development, run focused checks for the changed behavior. Use
`spotlessApply` only to fix formatting.
For resource, manifest, packaging, R8, flavor,
or release behavior changes, run the matching assemble/minify task.
For adapters, view-state mapping, menus, navigation, visible strings, or
performance-sensitive changes, include a focused AndroMeld smoke on an affected
complex real-app flow when a device is available.
Use meaningful regression checks for changed behavior; avoid tests that merely
repeat the implementation.

Local verification timing:

- During development, review and handoff for user acceptance, defer
  instrumentation tests until commit. Run them earlier only to fix the tests
  themselves, reproduce or verify a specific bug, or fulfill an explicit
  request. Limit early runs to the affected or requested scope.
- At handoff or before committing Android source or test changes, run
  `spotlessCheck`, `:app:checkArchitectureBoundaries` and the full FossDebug
  JVM suite on the combined change. For shared changes, also run
  `:shared:test :analysis:test :snapshot:jvmTest`. For changed KMP modules,
  run `compileCommonMainKotlinMetadata` and the host Native suite
  (`mingwX64Test` on Windows x64, `linuxX64Test` on Linux x64 or
  `macosArm64Test` on Apple Silicon).
- Before committing, review earlier results in the conversation. If passing
  real-device checks together cover the full change and the relevant inputs
  are unchanged, reuse them and skip repeat testing at commit time, including
  the local API 29 run. A focused smoke check alone is insufficient. Record
  the device, API and coverage actually verified.
- Otherwise, immediately before executing `git commit` for Android runtime,
  resource, instrumentation or managed test setup changes, run the full local
  [API 29 checks](.github/AGENTS.md#managed-android-tests) including restore
  with `python3 .github/scripts/managed_checks.py` on the final change.
  CI retains both managed API levels. For additional latest-API coverage use
  the selected development phone. A phone run does not verify the 16 KB image
  or disposable restore. Report these gaps when reusing phone results.
  If the user will commit manually, report pending checks.
- Reuse successful checks through commit and push while their relevant inputs
  remain unchanged. Avoid repeating full checks for intermediate edits.
- Report results by suite and API. If a required check is blocked or not run,
  say which and why. Do not describe partial results as a CI pass.

## Performance optimization workflow

- Before changing code, identify affected scenarios with
  `python3 performance/perf.py list` and query `baseline SCENARIO` using the
  [same environment and workload](performance/README.md). Check `history SCENARIO`
  for prior work. Prefer the approved match. Label an unapproved reference
  explicitly. Reuse compatible measurements across tasks and worktrees.
- Capture a pre-change run only for missing or invalid scenarios, to resolve
  drift/noise, or when attribution to this exact change requires a paired
  comparison. Register repeatable new probes or use the custom import format.
  Keep fixtures, rules, cache state, build type and device conditions comparable.
- Record each experiment with `run` or `import`, including original artifacts
  and input identity. Measure affected scenarios after the change. Check output
  equivalence separately and report run IDs, revisions, absolute values, deltas
  and uncertainty. Repeat borderline results with alternating old/new runs.
- Promote only explicitly accepted results with `promote RUN --scenario SCENARIO`.
  Preserve other approvals and history. Keep the performance database, installed
  app inventories, traces and reports outside Git. Existing instrumentation
  timing, device output and debug APK safeguards apply.

## Build and device safeguards

- Use existing Gradle and Android homes. If validation is blocked by environment
  permissions, follow the runtime approval flow; do not change cache locations
  to bypass it. Any authorized temporary home must use a writable path for the
  current OS, with `ANDROID_USER_HOME` and the debug keystore kept stable across
  installs.
- Keep `com.absinthe.libchecker.debug` installed after builds, tests, and UI
  validation. Update it in place and preserve its app data; never uninstall it
  unless the user explicitly requests removal. If a test runner removes the
  debug app during cleanup, reinstall the latest debug APK before finishing.
- Manual device launch after installing debug should target
  `com.absinthe.libchecker.debug`; `com.absinthe.libchecker` may be a separate
  release install used for snapshot export/import checks.
- For direct screen setup, use the existing intents and Debug shortcuts in
  [Agent navigation](docs/agent-debugging.md). Follow the real user path when
  testing search, gestures, transitions or Back.
- Device UI validation: prefer AndroMeld MCP Phone Screen sessions for visible
  launch, navigation, and UI-state checks. Use Gradle/adb for install and
  package-state operations only when needed. For performance/detail checks, use
  real complex packages instead of trivial sample apps when available.
- Files generated on test devices must be created only under `/data/local/tmp`
  (including screenshots, recordings, logs, traces, and snapshot exports).
  Never generate files in `/sdcard`, `Download`, or any other device directory.

## Style and naming

- Follow `.editorconfig`: UTF-8, 2-space indentation, final newline, no trailing
  whitespace.
- Kotlin and `.gradle.kts` formatting is enforced by Spotless/ktlint.
- Kotlin trailing commas are disabled.
- Keep dependency versions in `gradle/libs.versions.toml`; wire them through
  catalog aliases.
- Repositories are centralized in `settings.gradle.kts`; do not add module-level
  repositories.
- Prefer Kotlin for app code. Keep Java in existing Java-heavy parser/stub areas.

## Workspace

- Never revert or overwrite user changes, and never commit generated build
  output (`.gradle/`, `.kotlin/`, `app/build/`, `app/foss/`, or `app/market/`).
- Never broaden a narrow bug fix into an unrelated refactor.
- Never use destructive git commands such as `git reset --hard`, `git clean`, or
  checkout-based reverts unless the user explicitly requests them.
- For refactors, keep package moves mechanical and separate from behavior;
  avoid thin pass-through types and generated/build-output churn.
- Keep agent instructions limited to durable project constraints and commands.
  Replace stale or duplicate guidance instead of accumulating task history.
