package com.absinthe.libchecker.domain.app.buildmetadata

import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinBuildMetadataDetector.isKotlinModuleMetadataEntry
import com.absinthe.libchecker.utils.dex.DexArchiveScanner
import com.absinthe.libchecker.utils.dex.StreamingDexClassScanner
import com.absinthe.libchecker.utils.extensions.toClassDefType
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import java.io.File
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry

internal enum class UsageFailure { READ, BUDGET }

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
    return try {
      KotlinBuildMetadataDetector.detect(
        apk,
        zip,
        inferVersion = inferVersion,
        loadInferenceHints = loadInferenceHints,
        checkCancelled = checkCancelled,
        onReadFailure = onReadFailure,
        onR8Dex = onR8Dex
      ).also { checkCancelled() }
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      onReadFailure()
      KotlinBuildMetadata()
    }
  }

  fun readUsage(zip: IZipFile, checkCancelled: () -> Unit = {}): KotlinComposeUsage = readUsage(zip, KotlinComposeUsage(), checkCancelled)

  fun readUsage(zip: IZipFile, previous: KotlinComposeUsage, checkCancelled: () -> Unit): KotlinComposeUsage {
    checkCancelled()
    if (previous.kotlinDetected && previous.composeDetected) return previous
    val failures = previous.failures.toMutableSet()
    fun failed(error: Exception) {
      failures += if (error is StreamingDexClassScanner.ScanLimitExceeded) UsageFailure.BUDGET else UsageFailure.READ
    }
    fun present(name: String): Boolean = try {
      zip.getEntry(name)?.isDirectory == false
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      failed(e)
      false
    }
    var kotlin = previous.kotlin ?: if (kotlinEntries.any(::present)) UsageSource.ARCHIVE else null
    var compose = previous.compose ?: if (COMPOSE_VERSION_ENTRIES.any(::present)) UsageSource.ARCHIVE else null
    var knownEntries: List<ZipEntry>? = null
    if (kotlin == null || compose == null) {
      val dexEntries = mutableListOf<ZipEntry>()
      try {
        for (entry in zip.getZipEntries()) {
          checkCancelled()
          if (DexArchiveScanner.isDexEntryName(entry.name)) dexEntries.add(entry)
          if (entry.isDirectory) continue
          if (entry.name.isKotlinModuleMetadataEntry()) kotlin = UsageSource.ARCHIVE
          val name = entry.name.substringAfterLast('/')
          if (name.endsWith(".version") && (name.startsWith("androidx.compose.ui") || name.startsWith("androidx.compose.material"))) {
            compose = UsageSource.ARCHIVE
          }
          if (kotlin != null && compose != null) break
        }
        knownEntries = dexEntries
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        failed(e)
      }
    }
    val patterns = buildList {
      if (compose == null) add(composePattern)
      if (kotlin == null) addAll(KotlinUsageDetector.KOTLIN_DEX_PATTERNS)
    }
    val classes = DexArchiveScanner.scanDexClasses(zip, patterns, false, checkCancelled, ::failed, knownEntries)
    if (composePattern in classes) compose = UsageSource.CLASS
    if (classes.any { it in KotlinUsageDetector.KOTLIN_DEX_PATTERNS }) kotlin = UsageSource.CLASS
    if (kotlin == null && KotlinUsageDetector.scanRuntime(zip, checkCancelled, knownEntries, ::failed)) kotlin = UsageSource.RUNTIME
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
