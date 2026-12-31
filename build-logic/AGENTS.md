# Build configuration and release checks

- `build-logic/` owns shared Gradle conventions and custom plugins.
- Java toolchain: 25.
- SDK levels are configured in `build-logic/src/main/kotlin/Projects.kt`
  (`compileSdk = 37`, `targetSdk = 37`, `minSdk = 26`).
- `foss` is the default flavor. `market` adds Google/Firebase integrations.
- Version name/code come from `baseVersionName` plus git state in
  `build-logic/src/main/kotlin/Projects.kt`; build from a real git checkout.
  Stable requires the exact base version tag to point to HEAD.
- Keep `TYPESAFE_PROJECT_ACCESSORS` while `app/build.gradle.kts` uses
  `projects.hiddenApi`; trace warnings to their owner before changing build
  configuration.

## kapk dependency

The version catalog pins the published Maven coordinate. GitHub Packages requires
authentication even for public Maven modules. Set `githubPackagesUsername` and
`githubPackagesPassword` in `~/.gradle/gradle.properties` to a GitHub login and a
classic token with `read:packages`. CI supplies its job token through the matching
`ORG_GRADLE_PROJECT_` variables.

Without a configured username, Gradle looks up only kapk and its platform modules
in Maven Local. For a local build, run `./gradlew publishToMavenLocal` from the
matching kapk tag first. A sibling source checkout never overrides the dependency.

## Local release validation

- For R8 rule validation, inspect generated
  `app/build/outputs/mapping/*/configuration.txt` and `mapping.txt`.
  R8 validation alone does not prove release signing or packaging succeeds.
  Local market release/minify checks must exclude
  `:app:uploadCrashlyticsMappingFileMarketRelease`; the existing task graph
  otherwise executes a mapping upload. See `docs/rules-data.md`.
- When building the Market benchmark target locally, also exclude
  `:app:uploadCrashlyticsMappingFileMarketBenchmark`. Keep Google Services
  and Crashlytics resource generation scoped to Market. Check a previously
  built FOSS checkout as well as fresh outputs when updating these plugins.
- Release build: `./gradlew :app:assembleRelease -x :app:uploadCrashlyticsMappingFileMarketRelease`
- Market R8 rule check when full signing is blocked:
  `./gradlew :app:minifyMarketReleaseWithR8 -x :app:uploadCrashlyticsMappingFileMarketRelease`

For variant graph and Rules ownership checks, see [app checks](../app/AGENTS.md).
