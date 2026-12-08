package com.absinthe.libchecker.domain.app.buildmetadata

import android.content.pm.PackageInfo
import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.domain.app.detail.model.KotlinToolingMetadata
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.fromJson
import com.android.tools.smali.dexlib2.dexbacked.DexBackedClassDef
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.iface.value.ArrayEncodedValue
import com.android.tools.smali.dexlib2.iface.value.IntEncodedValue
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.InputStreamReader
import kotlinx.coroutines.CancellationException

internal data class KotlinBuildMetadata(
  val kotlinVersion: String? = null,
  val kotlinVersionSource: KotlinVersionSource? = null,
  val gradleVersion: String? = null,
  val javaVersion: String? = null
)

internal data class KotlinVersionInferenceHints(
  val packageName: String,
  val entryPointClassNames: Set<String>
) {
  companion object {
    fun from(
      packageInfo: PackageInfo,
      componentPackageInfo: PackageInfo? = null
    ): KotlinVersionInferenceHints {
      val packageName = packageInfo.packageName.orEmpty()
      val components = componentPackageInfo ?: packageInfo
      val entryPointClassNames = buildSet<String> {
        packageInfo.applicationInfo?.className?.let { add(it.qualifyClassName(packageName)) }
        components.applicationInfo?.className?.let { add(it.qualifyClassName(packageName)) }
        components.activities.orEmpty().forEach { activity ->
          activity.name?.let { add(it.qualifyClassName(packageName)) }
          activity.targetActivity?.let { add(it.qualifyClassName(packageName)) }
        }
        components.services.orEmpty().forEach { service ->
          service.name?.let { add(it.qualifyClassName(packageName)) }
        }
        components.receivers.orEmpty().forEach { receiver ->
          receiver.name?.let { add(it.qualifyClassName(packageName)) }
        }
        components.providers.orEmpty().forEach { provider ->
          provider.name?.let { add(it.qualifyClassName(packageName)) }
        }
        components.instrumentation.orEmpty().forEach { instrumentation ->
          instrumentation.name?.let { add(it.qualifyClassName(packageName)) }
        }
      }.filterTo(linkedSetOf(), String::isNotBlank)
      return KotlinVersionInferenceHints(packageName, entryPointClassNames)
    }
  }
}

private fun String.qualifyClassName(packageName: String): String {
  return when {
    startsWith('.') -> "$packageName$this"
    '.' !in this && packageName.isNotBlank() -> "$packageName.$this"
    else -> this
  }
}

internal enum class KotlinVersionSource {
  TOOLING_METADATA,
  DEX_ENTRY_POINTS,
  DEX_APP_NAMESPACE,
  DEX_METADATA,
  KOTLIN_MODULE
}

internal object KotlinBuildMetadataDetector {

  fun detect(
    apk: File,
    zip: IZipFile,
    inferVersion: Boolean = true,
    inferenceHints: KotlinVersionInferenceHints? = null,
    loadInferenceHints: (() -> KotlinVersionInferenceHints?)? = null,
    checkCancelled: () -> Unit = {},
    onReadFailure: () -> Unit = {},
    onR8Dex: ((DexBackedDexFile) -> Unit)? = null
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
    val scopedDexVersions = readDexMetadataVersions(apk, zip, checkCancelled, onReadFailure, needsInference, onR8Dex, hints)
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

  fun hasKotlinModuleMetadata(zip: IZipFile, checkCancelled: () -> Unit = {}): Boolean {
    return zip.getZipEntries().asSequence().any { entry ->
      checkCancelled()
      entry.isDirectory.not() && entry.name.isKotlinModuleMetadataEntry()
    }
  }

  private fun readToolingMetadata(zip: IZipFile, onReadFailure: () -> Unit, checkCancelled: () -> Unit): KotlinBuildMetadata {
    return runCatching {
      val entry = zip.getEntry(KOTLIN_TOOLING_METADATA_ENTRY) ?: return KotlinBuildMetadata()
      val json = InputStreamReader(zip.getInputStream(entry), Charsets.UTF_8).use { reader ->
        val buffer = CharArray(DEFAULT_BUFFER_SIZE)
        buildString {
          while (true) {
            checkCancelled()
            val count = reader.read(buffer)
            if (count < 0) break
            require(length + count <= 1024 * 1024) { "Oversized Kotlin tooling metadata" }
            append(buffer, 0, count)
          }
        }
      }
      val metadata = json.fromJson<KotlinToolingMetadata>() ?: run {
        onReadFailure()
        return@runCatching KotlinBuildMetadata()
      }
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

  private fun readDexMetadataVersions(
    apk: File,
    zip: IZipFile,
    checkCancelled: () -> Unit,
    onReadFailure: () -> Unit,
    readKotlin: Boolean,
    onR8Dex: ((DexBackedDexFile) -> Unit)?,
    hints: KotlinVersionInferenceHints?
  ): ScopedMetadataVersions? {
    val versions = MetadataVersions(hints)
    val complete = visitBuildMetadataDexFiles(apk, zip, readKotlin, onR8Dex != null, checkCancelled, onReadFailure) { dexFile ->
      onR8Dex?.invoke(dexFile)
      if (readKotlin) {
        val reader = ClassMetadataReader()
        dexFile.classes.forEachIndexed { index, classDef ->
          if (index % 256 == 0) checkCancelled()
          reader.read(classDef)?.let { versions.add(classDef.type, it) }
        }
      }
    }
    // Partial class metadata must not establish a Kotlin version, but other DEX visitors still run.
    return if (complete) versions.select() else null
  }

  // DEX indices are local to one file. Repeated annotations share their type
  // and element names, but dexlib decodes the strings on every access.
  private class ClassMetadataReader {
    private val kotlinTypes = mutableMapOf<Int, Boolean>()
    private val versionNames = mutableMapOf<Int, Boolean>()

    fun read(classDef: DexBackedClassDef): MetadataVersion? {
      val metadata = classDef.annotations.firstOrNull {
        kotlinTypes.getOrPut(it.typeIndex) { it.type == KOTLIN_METADATA_ANNOTATION }
      } ?: return null
      val element = metadata.elements.firstOrNull {
        versionNames.getOrPut(it.nameIndex) { it.name == KOTLIN_METADATA_VERSION_ELEMENT }
      } ?: return null
      val values = element.value as? ArrayEncodedValue ?: return null
      return values.value.mapNotNull { (it as? IntEncodedValue)?.value }.toMetadataVersion()
    }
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

  private fun readKotlinModuleVersions(
    zip: IZipFile,
    checkCancelled: () -> Unit,
    onReadFailure: () -> Unit
  ): Set<MetadataVersion> {
    return zip.getZipEntries().asSequence()
      .filter { entry -> entry.isDirectory.not() && entry.name.isKotlinModuleMetadataEntry() }
      .mapNotNull { entry ->
        checkCancelled()
        runCatching {
          DataInputStream(BufferedInputStream(zip.getInputStream(entry))).use { input ->
            val componentCount = input.readInt()
            if (componentCount !in MIN_VERSION_COMPONENTS..MAX_VERSION_COMPONENTS) {
              return@runCatching null
            }
            List(componentCount) { input.readInt() }.toMetadataVersion()
          }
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

  private fun List<Int>.toMetadataVersion(): MetadataVersion? {
    if (size < MIN_VERSION_COMPONENTS) return null
    val major = this[0]
    val minor = this[1]
    if (major !in MIN_VERSION_NUMBER..MAX_VERSION_NUMBER || minor !in 0..MAX_VERSION_NUMBER) {
      return null
    }
    return MetadataVersion(major, minor)
  }

  internal fun String.isKotlinModuleMetadataEntry(): Boolean {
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

  internal const val KOTLIN_TOOLING_METADATA_ENTRY = "kotlin-tooling-metadata.json"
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
