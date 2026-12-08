package com.absinthe.libchecker.domain.app.buildmetadata

import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinBuildMetadataDetector.isKotlinModuleMetadataEntry
import com.absinthe.libchecker.utils.dex.DexArchiveScanner
import com.absinthe.libchecker.utils.dex.StreamingDexClassScanner
import com.absinthe.libchecker.utils.extensions.toClassDefType
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import java.io.File
import java.util.concurrent.CancellationException

internal enum class UsageFailure { READ, BUDGET }

internal enum class UsageSource { ARCHIVE, CLASS, RUNTIME }

internal data class KotlinComposeUsage(
  val kotlin: UsageSource?,
  val compose: UsageSource?,
  val failures: Set<UsageFailure>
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

  fun readUsage(zip: IZipFile, checkCancelled: () -> Unit = {}): KotlinComposeUsage {
    checkCancelled()
    val failures = mutableSetOf<UsageFailure>()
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
    var kotlin = if (kotlinEntries.any(::present)) UsageSource.ARCHIVE else null
    var compose = if (COMPOSE_VERSION_ENTRIES.any(::present)) UsageSource.ARCHIVE else null
    if (kotlin == null || compose == null) {
      try {
        for (entry in zip.getZipEntries()) {
          checkCancelled()
          if (entry.isDirectory) continue
          if (entry.name.isKotlinModuleMetadataEntry()) kotlin = UsageSource.ARCHIVE
          val name = entry.name.substringAfterLast('/')
          if (name.endsWith(".version") && (name.startsWith("androidx.compose.ui") || name.startsWith("androidx.compose.material"))) {
            compose = UsageSource.ARCHIVE
          }
          if (kotlin != null && compose != null) break
        }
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
    val classes = DexArchiveScanner.scanDexClasses(zip, patterns, false, checkCancelled, ::failed)
    if (composePattern in classes) compose = UsageSource.CLASS
    if (classes.any { it in KotlinUsageDetector.KOTLIN_DEX_PATTERNS }) kotlin = UsageSource.CLASS
    if (kotlin == null && KotlinUsageDetector.scanRuntime(zip, checkCancelled, ::failed)) kotlin = UsageSource.RUNTIME
    checkCancelled()
    return KotlinComposeUsage(kotlin, compose, failures)
  }
}
