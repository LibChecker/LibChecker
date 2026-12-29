package com.absinthe.libchecker.domain.app.buildmetadata

import com.absinthe.libchecker.domain.app.buildmetadata.KotlinBuildMetadataDetector.isKotlinModuleMetadataEntry
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import io.github.libchecker.kapk.DexStringView

enum class UsageFailure { READ, BUDGET }

enum class UsageTarget { BOTH, KOTLIN, COMPOSE }

enum class UsageSource { ARCHIVE, CLASS, RUNTIME }

data class KotlinComposeUsage(
  val kotlin: UsageSource? = null,
  val compose: UsageSource? = null,
  val failures: Set<UsageFailure> = emptySet()
) {
  val kotlinDetected get() = kotlin != null
  val composeDetected get() = compose != null
}

object KotlinComposeEvidenceReader {
  private val composePattern = "Landroidx/compose/*"
  private val kotlinEntries = listOf(
    KotlinBuildMetadataDetector.KOTLIN_TOOLING_METADATA_ENTRY,
    "kotlin/kotlin.kotlin_builtins",
    "META-INF/services/kotlinx.coroutines.CoroutineExceptionHandler",
    "META-INF/services/kotlinx.coroutines.internal.MainDispatcherFactory"
  )

  fun <E : Any> readComposeVersion(
    zip: ApkBuildInput<E>,
    checkCancelled: () -> Unit = {},
    onReadFailure: () -> Unit = {}
  ): ComponentVersion? = zip.readComponentVersion(COMPOSE_VERSION_ENTRIES, checkCancelled, onReadFailure)

  fun <E : Any> readKotlinMetadata(
    zip: ApkBuildInput<E>,
    inferVersion: Boolean = true,
    loadInferenceHints: (() -> KotlinVersionInferenceHints?)? = null,
    checkCancelled: () -> Unit = {},
    onReadFailure: () -> Unit = {},
    onR8Dex: (suspend (DexStringView) -> Unit)? = null
  ): KotlinBuildMetadata {
    return runCatching {
      KotlinBuildMetadataDetector.detect(
        zip,
        inferVersion = inferVersion,
        loadInferenceHints = loadInferenceHints,
        checkCancelled = checkCancelled,
        onReadFailure = onReadFailure,
        onR8Dex = onR8Dex
      ).also { checkCancelled() }
    }.getOrElseRecoverable { e ->
      onReadFailure()
      KotlinBuildMetadata()
    }
  }

  fun <E : Any> readUsage(zip: ApkBuildInput<E>, checkCancelled: () -> Unit = {}): KotlinComposeUsage = readUsage(zip, KotlinComposeUsage(), checkCancelled)

  fun <E : Any> readUsage(
    zip: ApkBuildInput<E>,
    previous: KotlinComposeUsage,
    checkCancelled: () -> Unit,
    target: UsageTarget = UsageTarget.BOTH
  ): KotlinComposeUsage {
    checkCancelled()
    val wantKotlin = target != UsageTarget.COMPOSE
    val wantCompose = target != UsageTarget.KOTLIN
    if ((!wantKotlin || previous.kotlinDetected) && (!wantCompose || previous.composeDetected)) return previous
    val failures = previous.failures.toMutableSet()
    fun present(name: String): Boolean = runCatching {
      zip.find(name)?.let { !zip.isDirectory(it) } == true
    }.getOrElseRecoverable { e ->
      failures += UsageFailure.READ
      false
    }
    var kotlin = previous.kotlin ?: if (wantKotlin && kotlinEntries.any(::present)) UsageSource.ARCHIVE else null
    var compose = previous.compose ?: if (wantCompose && COMPOSE_VERSION_ENTRIES.any(::present)) UsageSource.ARCHIVE else null
    fun pending() = (wantKotlin && kotlin == null) || (wantCompose && compose == null)
    var knownEntries: List<E>? = null
    if (pending()) {
      val dexEntries = mutableListOf<E>()
      runCatching {
        for (entry in zip.entries()) {
          checkCancelled()
          val path = zip.name(entry)
          if (isDexEntryName(path)) dexEntries.add(entry)
          if (zip.isDirectory(entry)) continue
          if (wantKotlin && path.isKotlinModuleMetadataEntry()) kotlin = UsageSource.ARCHIVE
          if (wantCompose && path.endsWith(".version")) {
            val name = path.substringAfterLast('/')
            if (name.startsWith("androidx.compose.ui") || name.startsWith("androidx.compose.material")) compose = UsageSource.ARCHIVE
          }
          if (!pending()) break
        }
        knownEntries = dexEntries
      }.getOrElseRecoverable { e ->
        failures += UsageFailure.READ
      }
    }
    val patterns = buildList {
      if (wantCompose && compose == null) add(composePattern)
      if (wantKotlin && kotlin == null) addAll(KotlinRuntimeEvidence.KOTLIN_DEX_PATTERNS)
    }
    if (patterns.isEmpty()) return KotlinComposeUsage(kotlin, compose, failures).also { checkCancelled() }
    // Share the pass only if the entire archive fits the existing runtime budget.
    // Unknown sizes, damaged tables and larger archives retain independent reads
    // so partial class evidence and byte-budget failures keep their original meaning.
    val scan = zip.scanClasses(knownEntries, patterns, target != UsageTarget.BOTH, wantKotlin && kotlin == null, checkCancelled) { failures += it }
    val classes = scan.classes
    if (composePattern in classes) compose = UsageSource.CLASS
    if (classes.any { it in KotlinRuntimeEvidence.KOTLIN_DEX_PATTERNS }) kotlin = UsageSource.CLASS
    if (wantKotlin && kotlin == null) {
      val runtime = if (scan.runtimeMarkers != null) {
        KotlinRuntimeEvidence.hasSufficientKotlinRuntimeEvidence(scan.runtimeMarkers)
      } else {
        zip.scanRuntime(knownEntries, checkCancelled) { failures += it }
      }
      if (runtime) kotlin = UsageSource.RUNTIME
    }
    checkCancelled()
    return KotlinComposeUsage(kotlin, compose, failures)
  }
}

// Visit base first, then splits in stable path order. Stronger Kotlin evidence
// wins across members. Equal sources and Compose versions keep the first hit.
class PackageBuildVersions(
  loadHints: () -> KotlinVersionInferenceHints?,
  private val checkCancelled: () -> Unit
) {
  private val hints by lazy(LazyThreadSafetyMode.NONE, loadHints)
  var kotlin = KotlinBuildMetadata()
    private set
  var compose: String? = null
    private set

  fun <E : Any> readKotlin(
    zip: ApkBuildInput<E>,
    inferVersion: Boolean = true,
    onReadFailure: () -> Unit = {},
    onR8Dex: (suspend (DexStringView) -> Unit)? = null
  ) {
    val next = KotlinComposeEvidenceReader.readKotlinMetadata(
      zip,
      inferVersion = inferVersion && kotlin.kotlinVersionSource != KotlinVersionSource.TOOLING_METADATA,
      loadInferenceHints = { hints },
      checkCancelled = checkCancelled,
      onReadFailure = onReadFailure,
      onR8Dex = onR8Dex
    )
    val previousSource = kotlin.kotlinVersionSource
    val preferred = if (next.kotlinVersionSource != null && (previousSource == null || next.kotlinVersionSource < previousSource)) next else kotlin
    kotlin = preferred.copy(
      gradleVersion = kotlin.gradleVersion ?: next.gradleVersion,
      javaVersion = kotlin.javaVersion ?: next.javaVersion
    )
  }

  fun <E : Any> readCompose(zip: ApkBuildInput<E>, onReadFailure: () -> Unit = {}) {
    if (compose == null) compose = KotlinComposeEvidenceReader.readComposeVersion(zip, checkCancelled, onReadFailure)?.value
  }
}
