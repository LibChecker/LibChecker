package com.absinthe.libchecker.domain.app.buildmetadata

import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinBuildMetadataDetector.isKotlinModuleMetadataEntry
import com.absinthe.libchecker.utils.dex.DexArchiveScanner
import com.absinthe.libchecker.utils.dex.StreamingDexClassScanner
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.extensions.toClassDefType
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import java.io.File
import java.util.zip.ZipEntry

internal enum class UsageFailure { READ, BUDGET }

internal enum class UsageTarget { BOTH, KOTLIN, COMPOSE }

internal enum class UsageSource { ARCHIVE, CLASS, RUNTIME }

internal data class KotlinComposeUsage(
  val kotlin: UsageSource? = null,
  val compose: UsageSource? = null,
  val failures: Set<UsageFailure> = emptySet()
) {
  val kotlinDetected get() = kotlin != null
  val composeDetected get() = compose != null
}

internal object KotlinComposeEvidenceReader {
  private val composePattern = "androidx.compose.*".toClassDefType()
  private val kotlinEntries = listOf(
    KotlinBuildMetadataDetector.KOTLIN_TOOLING_METADATA_ENTRY,
    "kotlin/kotlin.kotlin_builtins",
    "META-INF/services/kotlinx.coroutines.CoroutineExceptionHandler",
    "META-INF/services/kotlinx.coroutines.internal.MainDispatcherFactory"
  )

  fun readComposeVersion(
    zip: IZipFile,
    checkCancelled: () -> Unit = {},
    onReadFailure: () -> Unit = {}
  ): ComponentVersion? = zip.readComponentVersion(COMPOSE_VERSION_ENTRIES, checkCancelled, onReadFailure)

  fun readKotlinMetadata(
    apk: File,
    zip: IZipFile,
    inferVersion: Boolean = true,
    loadInferenceHints: (() -> KotlinVersionInferenceHints?)? = null,
    checkCancelled: () -> Unit = {},
    onReadFailure: () -> Unit = {},
    onR8Dex: ((DexBackedDexFile) -> Unit)? = null
  ): KotlinBuildMetadata {
    return runCatching {
      KotlinBuildMetadataDetector.detect(
        apk,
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

  fun readUsage(zip: IZipFile, checkCancelled: () -> Unit = {}): KotlinComposeUsage = readUsage(zip, KotlinComposeUsage(), checkCancelled)

  fun readUsage(
    zip: IZipFile,
    previous: KotlinComposeUsage,
    checkCancelled: () -> Unit,
    target: UsageTarget = UsageTarget.BOTH
  ): KotlinComposeUsage {
    checkCancelled()
    val wantKotlin = target != UsageTarget.COMPOSE
    val wantCompose = target != UsageTarget.KOTLIN
    if ((!wantKotlin || previous.kotlinDetected) && (!wantCompose || previous.composeDetected)) return previous
    val failures = previous.failures.toMutableSet()
    fun failed(error: Exception) {
      failures += if (error is StreamingDexClassScanner.ScanLimitExceeded) UsageFailure.BUDGET else UsageFailure.READ
    }
    fun present(name: String): Boolean = runCatching {
      zip.getEntry(name)?.isDirectory == false
    }.getOrElseRecoverable { e ->
      failed(e)
      false
    }
    var kotlin = previous.kotlin ?: if (wantKotlin && kotlinEntries.any(::present)) UsageSource.ARCHIVE else null
    var compose = previous.compose ?: if (wantCompose && COMPOSE_VERSION_ENTRIES.any(::present)) UsageSource.ARCHIVE else null
    fun pending() = (wantKotlin && kotlin == null) || (wantCompose && compose == null)
    var knownEntries: List<ZipEntry>? = null
    if (pending()) {
      val dexEntries = mutableListOf<ZipEntry>()
      runCatching {
        for (entry in zip.getZipEntries()) {
          checkCancelled()
          if (DexArchiveScanner.isDexEntryName(entry.name)) dexEntries.add(entry)
          if (entry.isDirectory) continue
          if (wantKotlin && entry.name.isKotlinModuleMetadataEntry()) kotlin = UsageSource.ARCHIVE
          if (wantCompose && entry.name.endsWith(".version")) {
            val name = entry.name.substringAfterLast('/')
            if (name.startsWith("androidx.compose.ui") || name.startsWith("androidx.compose.material")) compose = UsageSource.ARCHIVE
          }
          if (!pending()) break
        }
        knownEntries = dexEntries
      }.getOrElseRecoverable { e ->
        failed(e)
      }
    }
    val patterns = buildList {
      if (wantCompose && compose == null) add(composePattern)
      if (wantKotlin && kotlin == null) addAll(KotlinUsageDetector.KOTLIN_DEX_PATTERNS)
    }
    // Share the pass only if the entire archive fits the existing runtime budget.
    // Unknown sizes, damaged tables and larger archives retain independent reads
    // so partial class evidence and byte-budget failures keep their original meaning.
    val probe = if (wantKotlin && kotlin == null) KotlinUsageDetector.runtimeProbe(knownEntries) else null
    val classes = DexArchiveScanner.scanDexClasses(zip, patterns, target != UsageTarget.BOTH, checkCancelled, ::failed, knownEntries, probe)
    if (composePattern in classes) compose = UsageSource.CLASS
    if (classes.any { it in KotlinUsageDetector.KOTLIN_DEX_PATTERNS }) kotlin = UsageSource.CLASS
    if (wantKotlin && kotlin == null) {
      val runtime = if (probe != null && probe.complete) {
        KotlinUsageDetector.hasSufficientKotlinRuntimeEvidence(probe.matches)
      } else {
        KotlinUsageDetector.scanRuntime(zip, checkCancelled, knownEntries, ::failed)
      }
      if (runtime) kotlin = UsageSource.RUNTIME
    }
    checkCancelled()
    return KotlinComposeUsage(kotlin, compose, failures)
  }
}

// Visit base first, then splits in stable path order. Stronger Kotlin evidence
// wins across members. Equal sources and Compose versions keep the first hit.
internal class PackageBuildVersions(
  loadHints: () -> KotlinVersionInferenceHints?,
  private val checkCancelled: () -> Unit
) {
  private val hints by lazy(LazyThreadSafetyMode.NONE, loadHints)
  var kotlin = KotlinBuildMetadata()
    private set
  var compose: String? = null
    private set

  fun readKotlin(
    apk: File,
    zip: IZipFile,
    inferVersion: Boolean = true,
    onReadFailure: () -> Unit = {},
    onR8Dex: ((DexBackedDexFile) -> Unit)? = null
  ) {
    val next = KotlinComposeEvidenceReader.readKotlinMetadata(
      apk,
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

  fun readCompose(zip: IZipFile, onReadFailure: () -> Unit = {}) {
    if (compose == null) compose = KotlinComposeEvidenceReader.readComposeVersion(zip, checkCancelled, onReadFailure)?.value
  }
}
