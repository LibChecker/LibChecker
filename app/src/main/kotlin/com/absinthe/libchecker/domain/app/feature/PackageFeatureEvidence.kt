package com.absinthe.libchecker.domain.app.feature

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.database.entity.CURRENT_FEATURE_SCAN
import com.absinthe.libchecker.database.entity.FeatureUpdate
import com.absinthe.libchecker.database.entity.Features
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.app.ResolvedApks
import com.absinthe.libchecker.domain.app.buildmetadata.ComposeResourcesDetector.COMPOSE_RESOURCES_ASSET_PREFIX
import com.absinthe.libchecker.domain.app.buildmetadata.ComposeResourcesDetector.confirmComposeResources
import com.absinthe.libchecker.domain.app.buildmetadata.ComposeResourcesDetector.hasComposePayload
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinBuildMetadata
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinBuildMetadataDetector.isKotlinModuleMetadataEntry
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinComposeEvidenceReader
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinComposeUsage
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinVersionInferenceHints
import com.absinthe.libchecker.domain.app.buildmetadata.PackageBuildVersions
import com.absinthe.libchecker.domain.app.buildmetadata.R8BuildMetadataDetector
import com.absinthe.libchecker.domain.app.buildmetadata.readAgpVersion
import com.absinthe.libchecker.domain.app.feature.PackageFeatureDetector.collectFeatures
import com.absinthe.libchecker.domain.app.feature.PackageFeatureDetector.getNonArchiveFeatures
import com.absinthe.libchecker.domain.app.model.AppFunctionInfo
import com.absinthe.libchecker.domain.app.repository.AppListRepository
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.apk.AppFunctionReader
import com.absinthe.libchecker.utils.apk.font.BundledFontEntry
import com.absinthe.libchecker.utils.apk.font.BundledFontScanner
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer.isPageSizeCompat
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import java.io.File
import java.util.Collections
import java.util.zip.ZipEntry
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class PackageFeatureEvidence(
  val flags: Int,
  val update: FeatureUpdate? = null,
  val kotlin: KotlinBuildMetadata = KotlinBuildMetadata(),
  val compose: String? = null,
  val agp: String? = null,
  val r8: Set<String> = emptySet(),
  val fonts: List<BundledFontEntry> = emptyList(),
  val appFunctions: List<AppFunctionInfo> = emptyList(),
  val hasComposeResources: Boolean = false,
  val isPageSizeCompat: Boolean = false
)

// Detail and AppFunctions share one base/split pass. Only the installed source
// can reuse an installation mask or publish the result of a fresh scan.
internal suspend fun readPackageFeatures(
  source: AnalysisSource,
  installedAppRepository: InstalledAppRepository,
  appListRepository: AppListRepository,
  cachedFeatures: Int = 0,
  includeR8: Boolean = false
): PackageFeatureEvidence {
  val info = source.info
  val context = currentCoroutineContext()
  context.ensureActive()
  if (source is AnalysisSource.Preview) return PackageFeatureEvidence(0)
  val installed = source is AnalysisSource.Installed
  val previous = if (installed && cachedFeatures != -1) cachedFeatures else 0
  val members = source.resolveApks(context::ensureActive)
  val archive = runCatching {
    info.applicationInfo?.sourceDir?.let { ZipFileCompat(File(it)) }
  }.getOrElseRecoverable { null }
  val evidence = archive?.use { base ->
    readArchiveEvidence(info, members, base, installedAppRepository, previous, includeR8, !installed, context::ensureActive)
  } ?: PackageFeatureEvidence(
    info.getNonArchiveFeatures() or previous,
    // Independent declarations may still be readable in a split if the base is unavailable.
    appFunctions = AppFunctionReader.read(info, context::ensureActive)
  )
  context.ensureActive()
  if (installed && evidence.update != null && members.revision.isCurrent(requireReadable = false)) appListRepository.updateFeatures(listOf(evidence.update))
  context.ensureActive()
  return evidence
}

private fun readArchiveEvidence(
  packageInfo: PackageInfo,
  members: ResolvedApks,
  base: ZipFileCompat,
  installedAppRepository: InstalledAppRepository,
  previous: Int,
  includeR8: Boolean,
  isApk: Boolean,
  checkCancelled: () -> Unit
): PackageFeatureEvidence {
  val apk = File(requireNotNull(packageInfo.applicationInfo?.sourceDir))
  val splits = members.files.drop(1).sorted()
  val scan = previous and CURRENT_FEATURE_SCAN == 0
  val versions = PackageBuildVersions(
    loadHints = {
      checkCancelled()
      val components = if (isApk) {
        null
      } else {
        installedAppRepository.getPackageInfo(
          packageName = packageInfo.packageName,
          flags = KOTLIN_INFERENCE_PACKAGE_FLAGS,
          resolveFrozenArchiveInfo = false
        )
      }
      KotlinVersionInferenceHints.from(packageInfo, components)
    },
    checkCancelled = checkCancelled
  )
  val r8 = linkedSetOf<String>()
  val functions = AppFunctionReader.Scan(checkCancelled)
  val baseEntries = base.featureEntries(checkCancelled)
  val fonts = readOptional { BundledFontScanner(packageInfo.packageName, apk.path, baseEntries, checkCancelled) }
  var usage = KotlinComposeUsage()
  var failed = !members.complete
  var hasPayload = false
  // A later split may supply usage for a version in an earlier member.
  val inspectSet = scan && splits.isNotEmpty()
  fun read(file: File, zip: IZipFile) {
    functions.collect(file.path, zip)
    if (!hasPayload) hasPayload = readOptional { zip.hasComposePayload(checkCancelled) } == true
    if (scan) usage = KotlinComposeEvidenceReader.readUsage(zip, usage, checkCancelled)
    if (inspectSet || usage.kotlinDetected || previous and Features.KOTLIN_USED != 0) {
      if (includeR8) {
        versions.readKotlin(file, zip, onR8Dex = { dex -> r8.addAll(R8BuildMetadataDetector.detect(dex, checkCancelled = checkCancelled)) })
      } else {
        versions.readKotlin(file, zip)
      }
    } else if (includeR8) {
      readOptional { r8.addAll(R8BuildMetadataDetector.detect(file, zip, checkCancelled = checkCancelled)) }
    }
    if (inspectSet || usage.composeDetected || previous and Features.JETPACK_COMPOSE != 0) {
      versions.readCompose(zip)
    }
  }
  read(apk, baseEntries)
  for (file in splits) {
    checkCancelled()
    runCatching {
      ZipFileCompat(file).use { split ->
        val entries = split.featureEntries(checkCancelled)
        read(file, entries)
        readOptional { fonts?.scanSplit(file.path, entries) }
      }
    }.getOrElseRecoverable { failed = true }
  }
  checkCancelled()
  val agp = base.readAgpVersion(checkCancelled)
  val update = if (scan) packageInfo.collectFeatures(base, usage, failed, checkCancelled, agp) else null
  val flags = when {
    update == null -> previous
    update.complete -> update.flags
    else -> update.flags or previous
  }
  val xposed = if (!scan && readOptional { base.getEntry(XPOSED_MODULE_PROP_ENTRY) != null } == true) Features.XPOSED_MODULE else 0
  return PackageFeatureEvidence(
    flags = flags or packageInfo.getNonArchiveFeatures() or xposed,
    update = update,
    kotlin = versions.kotlin,
    compose = versions.compose,
    agp = agp.version,
    r8 = r8,
    fonts = fonts?.entries.orEmpty(),
    appFunctions = functions.finish(members.files.map(File::getPath), base),
    hasComposeResources = hasPayload && !failed && readOptional { packageInfo.confirmComposeResources(baseEntries, splits, checkCancelled) } == true,
    isPageSizeCompat = OsUtils.atLeastBaklava() && packageInfo.isPageSizeCompat(base)
  )
}

// Only the font, Compose and build metadata readers enumerate this borrowed view.
// Named lookups still see the complete archive. On oversized or unreadable directories
// let each reader handle its own errors and early exits as it would without the index.
internal fun IZipFile.featureEntries(checkCancelled: () -> Unit): IZipFile = readOptional {
  val candidates = mutableListOf<ZipEntry>()
  var remaining = 1024 * 1024
  var payloadFound = false
  for (entry in getZipEntries()) {
    checkCancelled()
    if (entry.isDirectory) continue
    val name = entry.name
    if (!payloadFound && name.startsWith(COMPOSE_RESOURCES_ASSET_PREFIX)) {
      payloadFound = true
    } else if (!BundledFontScanner.isFontName(name) && !name.endsWith(".version") &&
      !name.isKotlinModuleMetadataEntry() && !name.contains(".dex")
    ) {
      continue
    }
    remaining -= (name.length + entry.comment.orEmpty().length) * 2 + (entry.extra?.size ?: 0)
    if (remaining < 0 || candidates.size >= 4096) return this
    candidates.add(entry)
  }
  object : IZipFile by this {
    override fun getZipEntries() = Collections.enumeration(candidates)
    override fun close() = Unit
  }
} ?: this

private inline fun <T> readOptional(read: () -> T): T? = runCatching {
  read()
}.getOrElseRecoverable { e ->
  null
}

private const val XPOSED_MODULE_PROP_ENTRY = "META-INF/xposed/module.prop"

private const val KOTLIN_INFERENCE_PACKAGE_FLAGS = PackageManager.GET_ACTIVITIES or
  PackageManager.GET_SERVICES or
  PackageManager.GET_RECEIVERS or
  PackageManager.GET_PROVIDERS or
  PackageManager.GET_INSTRUMENTATION
