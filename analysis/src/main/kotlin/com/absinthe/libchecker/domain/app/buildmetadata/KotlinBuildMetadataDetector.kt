package com.absinthe.libchecker.domain.app.buildmetadata

import com.absinthe.libchecker.domain.app.detail.model.KotlinToolingMetadata
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import io.github.libchecker.kapk.DexStringView
import io.github.libchecker.kapk.visitClassIntArrays
import kotlinx.coroutines.CancellationException

data class KotlinBuildMetadata(
  val kotlinVersion: String? = null,
  val kotlinVersionSource: KotlinVersionSource? = null,
  val gradleVersion: String? = null,
  val javaVersion: String? = null
)

data class KotlinVersionInferenceHints(
  val packageName: String,
  val entryPointClassNames: Set<String>
) {
  companion object
}

enum class KotlinVersionSource {
  TOOLING_METADATA,
  DEX_ENTRY_POINTS,
  DEX_APP_NAMESPACE,
  DEX_METADATA,
  KOTLIN_MODULE
}

const val KOTLIN_METADATA_ANNOTATION = "Lkotlin/Metadata;"

object KotlinBuildMetadataDetector {
  private val toolingJson = kotlinx.serialization.json.Json {
    ignoreUnknownKeys = true
    explicitNulls = false
  }

  fun <E : Any> detect(
    zip: ApkBuildInput<E>,
    inferVersion: Boolean = true,
    inferenceHints: KotlinVersionInferenceHints? = null,
    loadInferenceHints: (() -> KotlinVersionInferenceHints?)? = null,
    checkCancelled: () -> Unit = {},
    onReadFailure: () -> Unit = {},
    onR8Dex: (suspend (DexStringView) -> Unit)? = null
  ): KotlinBuildMetadata {
    checkCancelled()
    val toolingMetadata = readToolingMetadata(zip, onReadFailure, checkCancelled)
    val needsInference = toolingMetadata.kotlinVersion == null && inferVersion
    if (!needsInference && onR8Dex == null) return toolingMetadata

    val hints = runCatching {
      if (needsInference) loadInferenceHints?.invoke() ?: inferenceHints else null
    }.getOrElseRecoverable { e ->
      onReadFailure()
      inferenceHints
    }
    val scopedDexVersions = readDexMetadataVersions(zip, checkCancelled, onReadFailure, needsInference, onR8Dex, hints)
    if (!needsInference) return toolingMetadata
    if (scopedDexVersions != null) {
      val version = scopedDexVersions.versions.singleOrNull() ?: return toolingMetadata
      return toolingMetadata.copy(
        kotlinVersion = listOf(version).toDisplayString(),
        kotlinVersionSource = scopedDexVersions.source
      )
    }

    val moduleVersions = readKotlinModuleVersions(zip, checkCancelled, onReadFailure)
    val moduleVersion = moduleVersions.singleOrNull()
    if (moduleVersion != null) {
      return toolingMetadata.copy(
        kotlinVersion = listOf(moduleVersion).toDisplayString(),
        kotlinVersionSource = KotlinVersionSource.KOTLIN_MODULE
      )
    }
    return toolingMetadata
  }

  private fun <E : Any> readToolingMetadata(zip: ApkBuildInput<E>, onReadFailure: () -> Unit, checkCancelled: () -> Unit): KotlinBuildMetadata {
    return runCatching {
      val entry = zip.find(KOTLIN_TOOLING_METADATA_ENTRY) ?: return KotlinBuildMetadata()
      val json = zip.readText(entry, 1024 * 1024, checkCancelled)
      val metadata = toolingJson.decodeFromString<KotlinToolingMetadata>(json)
      val kotlinAndroidTarget = metadata.projectTargets?.find { target ->
        target.target == KOTLIN_ANDROID_TARGET
      }
      val kotlinVersion = metadata.buildPluginVersion.takeIf { version ->
        version.isNotBlank() &&
          (metadata.buildPlugin == KOTLIN_ANDROID_PLUGIN || kotlinAndroidTarget != null)
      }
      val gradleVersion = metadata.buildSystemVersion.takeIf { version ->
        metadata.buildSystem == GRADLE_BUILD_SYSTEM && version.isNotBlank()
      }
      val sourceCompatibility = kotlinAndroidTarget?.extras?.android?.sourceCompatibility
      val javaVersion = sourceCompatibility?.takeIf { version ->
        version.isNotBlank() && version.all(Char::isDigit)
      }
      KotlinBuildMetadata(
        kotlinVersion = kotlinVersion,
        kotlinVersionSource = kotlinVersion?.let { KotlinVersionSource.TOOLING_METADATA },
        gradleVersion = gradleVersion,
        javaVersion = javaVersion
      )
    }.getOrElse {
      if (it is CancellationException) throw it
      onReadFailure()
      KotlinBuildMetadata()
    }
  }

  private fun <E : Any> readDexMetadataVersions(
    zip: ApkBuildInput<E>,
    checkCancelled: () -> Unit,
    onReadFailure: () -> Unit,
    readKotlin: Boolean,
    onR8Dex: (suspend (DexStringView) -> Unit)?,
    hints: KotlinVersionInferenceHints?
  ): ScopedMetadataVersions? {
    val versions = MetadataVersions(hints)
    val descriptor = if (readKotlin) KOTLIN_METADATA_ANNOTATION else null
    val complete = zip.visitDex(descriptor, onR8Dex, checkCancelled, onReadFailure) { dexFile ->
      onR8Dex?.invoke(dexFile.strings)
      // String IDs are sorted in a DEX. Only a real class annotation supplies a version.
      if (readKotlin && dexFile.findString(KOTLIN_METADATA_ANNOTATION).getOrThrow() != null) {
        dexFile.visitClassIntArrays(KOTLIN_METADATA_ANNOTATION, KOTLIN_METADATA_VERSION_ELEMENT, onClass = { index, _ ->
          if (index % 64 == 0) checkCancelled()
        }) { owner, values ->
          if (values.size >= MIN_VERSION_COMPONENTS) metadataVersion(values[0], values[1])?.let { versions.add(owner, it) }
        }.getOrThrow()
      }
    }
    // A failed member cannot establish a Kotlin version. Other DEX visitors still run.
    return if (complete) versions.select() else null
  }

  // Retain only distinct versions and namespace counts across DEX files.
  private class MetadataVersions(private val hints: KotlinVersionInferenceHints?) {
    private val all = linkedSetOf<MetadataVersion>()
    private val entryPoints = linkedSetOf<MetadataVersion>()
    private val appEntryPoints = linkedSetOf<MetadataVersion>()
    private val namespaceCounts = mutableMapOf<MetadataVersion, Int>()
    private val namespace = hints?.packageName.orEmpty()
    private val namespacePrefix = "$namespace."
    private val countNamespace = namespace.isUsefulNamespace()

    fun add(type: String, version: MetadataVersion) {
      all.add(version)
      if (hints == null) return
      val className = type.toClassName()
      val inApp = namespace.isNotBlank() && (className == namespace || className.startsWith(namespacePrefix))
      if (className in hints.entryPointClassNames) {
        entryPoints.add(version)
        if (inApp) appEntryPoints.add(version)
      }
      if (countNamespace && inApp) namespaceCounts[version] = (namespaceCounts[version] ?: 0) + 1
    }

    fun select(): ScopedMetadataVersions? {
      val preferred = appEntryPoints.ifEmpty { entryPoints }
      return when {
        preferred.isNotEmpty() -> ScopedMetadataVersions(preferred, KotlinVersionSource.DEX_ENTRY_POINTS)
        namespaceCounts.isNotEmpty() -> ScopedMetadataVersions(selectDominantVersions(namespaceCounts), KotlinVersionSource.DEX_APP_NAMESPACE)
        all.isNotEmpty() -> ScopedMetadataVersions(all, KotlinVersionSource.DEX_METADATA)
        else -> null
      }
    }
  }

  private fun selectDominantVersions(counts: Map<MetadataVersion, Int>): Set<MetadataVersion> {
    val size = counts.values.sum()
    val dominant = counts.entries.maxWithOrNull(
      compareBy<Map.Entry<MetadataVersion, Int>> { it.value }
        .thenBy { it.key.major }
        .thenBy { it.key.minor }
    )
    return if (
      dominant != null &&
      size >= MIN_DOMINANT_SAMPLE_SIZE &&
      dominant.value.toDouble() / size >= MIN_DOMINANT_SHARE
    ) {
      setOf(dominant.key)
    } else {
      counts.keys
    }
  }

  private fun <E : Any> readKotlinModuleVersions(
    zip: ApkBuildInput<E>,
    checkCancelled: () -> Unit,
    onReadFailure: () -> Unit
  ): Set<MetadataVersion> {
    return zip.entries()
      .filter { entry -> !zip.isDirectory(entry) && zip.name(entry).isKotlinModuleMetadataEntry() }
      .mapNotNull { entry ->
        checkCancelled()
        runCatching {
          zip.versionHeader(entry, MIN_VERSION_COMPONENTS..MAX_VERSION_COMPONENTS)?.toMetadataVersion()
        }.getOrElse {
          if (it is CancellationException) throw it
          onReadFailure()
          null
        }
      }
      .toSet()
  }

  private fun Collection<MetadataVersion>.toDisplayString(): String {
    return sortedWith(
      compareByDescending<MetadataVersion> { it.major }
        .thenByDescending { it.minor }
    ).joinToString(" / ") { version ->
      "${version.major}.${version.minor}.x"
    }
  }

  private fun List<Int>.toMetadataVersion() = if (size >= MIN_VERSION_COMPONENTS) metadataVersion(this[0], this[1]) else null

  private fun metadataVersion(major: Int, minor: Int): MetadataVersion? {
    if (major !in MIN_VERSION_NUMBER..MAX_VERSION_NUMBER || minor !in 0..MAX_VERSION_NUMBER) {
      return null
    }
    return MetadataVersion(major, minor)
  }

  fun String.isKotlinModuleMetadataEntry(): Boolean {
    return startsWith(KOTLIN_MODULE_DIRECTORY) && endsWith(KOTLIN_MODULE_SUFFIX)
  }

  private fun String.isUsefulNamespace(): Boolean {
    return isNotBlank() && count { character -> character == '.' } >= MIN_NAMESPACE_DOTS
  }

  private fun String.toClassName(): String {
    return removePrefix("L").removeSuffix(";").replace('/', '.')
  }

  private data class ScopedMetadataVersions(
    val versions: Set<MetadataVersion>,
    val source: KotlinVersionSource
  )

  private data class MetadataVersion(
    val major: Int,
    val minor: Int
  )

  const val KOTLIN_TOOLING_METADATA_ENTRY = "kotlin-tooling-metadata.json"
  private const val KOTLIN_ANDROID_TARGET = "org.jetbrains.kotlin.gradle.plugin.mpp.KotlinAndroidTarget"
  private const val KOTLIN_ANDROID_PLUGIN = "org.jetbrains.kotlin.gradle.plugin.KotlinAndroidPluginWrapper"
  private const val GRADLE_BUILD_SYSTEM = "Gradle"
  private const val KOTLIN_METADATA_VERSION_ELEMENT = "mv"
  private const val KOTLIN_MODULE_DIRECTORY = "META-INF/"
  private const val KOTLIN_MODULE_SUFFIX = ".kotlin_module"
  private const val MIN_VERSION_COMPONENTS = 2
  private const val MAX_VERSION_COMPONENTS = 16
  private const val MIN_VERSION_NUMBER = 1
  private const val MAX_VERSION_NUMBER = 99
  private const val MIN_DOMINANT_SAMPLE_SIZE = 3
  private const val MIN_DOMINANT_SHARE = 2.0 / 3.0
  private const val MIN_NAMESPACE_DOTS = 2
}
