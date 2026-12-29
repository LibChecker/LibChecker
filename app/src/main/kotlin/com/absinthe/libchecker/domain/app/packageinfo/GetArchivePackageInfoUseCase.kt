package com.absinthe.libchecker.domain.app.packageinfo

import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ComponentInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageInfoHidden
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.content.pm.ServiceInfo
import android.content.res.Resources
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import com.absinthe.libchecker.app.SystemServices
import com.absinthe.libchecker.compat.PackageManagerCompat
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.app.ResolvedApks
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.apk.APKSParser
import com.absinthe.libchecker.utils.apk.XAPKParser
import com.absinthe.libchecker.utils.apk.apkVersionCode
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.manifest.FullManifestReader
import com.absinthe.libchecker.utils.manifest.ManifestReader
import dev.rikka.tools.refine.Refine
import io.github.libchecker.kapk.AndroidValue
import java.io.File
import timber.log.Timber

class GetArchivePackageInfoUseCase {

  operator fun invoke(file: File): PackageInfo? = read(file)?.packageInfo

  fun read(file: File, checkCancelled: () -> Unit = {}): ArchivePackage? {
    val unresolvedFlags = mutableMapOf<ComponentInfo, ArchiveComponentFlags>()
    val packageInfo = getPackageArchiveInfo(file)
      ?: getManifestPackageInfo(file, unresolvedFlags)
      ?: getApksPackageInfo(file)
      ?: getXapkPackageInfo(file)
      ?: return null
    // GET_ACTIVITIES was requested. An empty archive must not trigger an installed-package lookup.
    if (packageInfo.activities == null) packageInfo.activities = emptyArray()
    val archive = ArchivePackage(packageInfo, unresolvedFlags)
    val app = packageInfo.applicationInfo ?: return archive
    if (app.splitSourceDirs.isNullOrEmpty()) return archive

    val members = archive.source.resolveApks(checkCancelled)
    // The original paths remain candidates for retries. Never zip a filtered name
    // array with a longer, unfiltered list of candidates.
    members.splitNames?.takeIf { it.size == app.splitSourceDirs?.size }?.let { packageInfo.splitNames = it.copyOf() }
    val components = archive.source.declarations.read(members, checkCancelled)
    packageInfo.activities = components.info.activities
    packageInfo.services = components.info.services
    packageInfo.providers = components.info.providers
    packageInfo.receivers = components.info.receivers
    unresolvedFlags.putAll(components.flags)
    return archive
  }

  private fun getPackageArchiveInfo(file: File): PackageInfo? {
    return PackageManagerCompat.getPackageArchiveInfo(file.path, PACKAGE_INFO_FLAGS)
      ?.also { packageInfo ->
        packageInfo.applicationInfo?.let { applicationInfo ->
          applicationInfo.sourceDir = file.path
          applicationInfo.publicSourceDir = file.path
        }
      }
      ?: run {
        Timber.w("Failed to get PackageArchiveInfo")
        null
      }
  }

  @Suppress("DEPRECATION")
  private fun getManifestPackageInfo(
    file: File,
    unresolvedFlags: MutableMap<ComponentInfo, ArchiveComponentFlags>
  ): PackageInfo? {
    val bytes = ManifestReader.readManifest(file) ?: return null
    val identity = runCatching {
      ManifestReader.getApkIdentity(bytes)
    }.getOrElse { e ->
      if (e !is Exception) throw e
      Timber.w(e, "Invalid archive manifest")
      return null
    }
    val packageName = identity["package"]?.takeIf { it.isNotBlank() } ?: return null
    val manifestReader = FullManifestReader(bytes)
    val properties = manifestReader.properties
    val isOverlay = properties["overlay"] == true
    // Android's package parser requires a base manifest even when opening just one split.
    if (!isOverlay && identity["split"].isNullOrBlank()) return null
    val appInfo = buildApplicationInfo(file, packageName, properties)
    val resources = appInfo.archiveResources()
    appInfo.metaData = manifestReader.metadata.toMetadataBundle(resources)

    return PackageInfo().apply {
      this.packageName = packageName
      versionName = properties["versionName"] as? String
      val version = identity.apkVersionCode()
      if (OsUtils.atLeastP()) {
        longVersionCode = version
      } else {
        versionCode = version.toInt()
      }
      sharedUserId = properties["sharedUserId"] as? String
      applicationInfo = appInfo
      requestedPermissions = manifestReader.permissionList.toTypedArray()
      requestedPermissionsFlags = IntArray(manifestReader.permissionList.size)
      mergeComponents(listOf(manifestReader), appInfo, resources, unresolvedFlags)
      if (isOverlay) {
        runCatching {
          Refine.unsafeCast<PackageInfoHidden>(this).overlayTarget = properties["targetPackage"] as? String
        }.onFailure {
          Timber.w(it, "Failed to mark archive as overlay")
        }
      }
    }
  }

  private fun getApksPackageInfo(file: File): PackageInfo? {
    val packageInfo = APKSParser(file, PACKAGE_INFO_FLAGS).getPackageInfo()
    if (packageInfo == null) {
      Timber.w("Not APKS file")
    }
    return packageInfo
  }

  private fun getXapkPackageInfo(file: File): PackageInfo? {
    return XAPKParser(file, PACKAGE_INFO_FLAGS).getPackageInfo()
      ?: run {
        Timber.w("Not XAPK file")
        null
      }
  }

  private companion object {
    private val PACKAGE_INFO_FLAGS = PackageManager.GET_SERVICES or
      PackageManager.GET_ACTIVITIES or
      PackageManager.GET_RECEIVERS or
      PackageManager.GET_PROVIDERS or
      PackageManager.GET_PERMISSIONS or
      PackageManager.GET_META_DATA or
      PackageManager.MATCH_DISABLED_COMPONENTS or
      PackageManager.MATCH_UNINSTALLED_PACKAGES
  }
}

// ComponentInfo requires primitive booleans even when a standalone split lacks a referenced resource.
data class ArchiveComponentFlags(val enabled: Boolean?, val exported: Boolean?)

data class ArchivePackage(
  val packageInfo: PackageInfo,
  val unresolvedFlags: Map<ComponentInfo, ArchiveComponentFlags>,
  internal val source: AnalysisSource.Archive = AnalysisSource.Archive(packageInfo)
)

// Capture the base arrays before publishing the initial merge. A repaired or
// replaced split must be merged from the base, never from the previous result.
internal class ArchiveDeclarations(base: PackageInfo) {
  private val app = requireNotNull(base.applicationInfo)
  private val owner = base.packageName
  private val baseServices = base.services
  private val baseActivities = base.activities
  private val baseReceivers = base.receivers
  private val baseProviders = base.providers
  private val basePermissions = base.requestedPermissions

  internal class Result(
    val info: PackageInfo,
    val flags: Map<ComponentInfo, ArchiveComponentFlags>,
    val members: ResolvedApks,
    val complete: Boolean
  )

  @Volatile private var cached: Result? = null

  fun read(members: ResolvedApks, checkCancelled: () -> Unit): Result {
    checkCancelled()
    cached?.takeIf { it.members.revision == members.revision && members.complete }?.let { return it }
    var complete = members.selectionKnown
    val manifests = members.files.drop(1).mapNotNull { split ->
      checkCancelled()
      runCatching { FullManifestReader.readChecked(split) }.getOrElseRecoverable {
        Timber.w(it, "Cannot read split components: %s", split)
        complete = false
        null
      }
    }
    checkCancelled()
    val resources = members.forResources(app).let {
      if (it.packageName == owner) it else ApplicationInfo(it).apply { packageName = owner }
    }
    val flags = mutableMapOf<ComponentInfo, ArchiveComponentFlags>()
    val info = PackageInfo().apply {
      packageName = owner
      applicationInfo = resources
      requestedPermissions = basePermissions
      services = baseServices
      activities = baseActivities
      receivers = baseReceivers
      providers = baseProviders
      mergeComponents(manifests, resources, resources.archiveResources(), flags)
    }
    checkCancelled()
    return Result(info, flags, members, complete && members.revision.isCurrent()).also {
      if (it.complete && members.complete) cached = it
    }
  }
}

private fun ApplicationInfo.archiveResources() = lazy(LazyThreadSafetyMode.NONE) {
  runCatching {
    SystemServices.packageManager.getResourcesForApplication(this)
  }.getOrElse { failure ->
    if (failure !is PackageManager.NameNotFoundException) throw failure
    Resources.getSystem()
  }
}

// PackageManager parsed only the base. Keep its resolved values and merge split
// declarations independently by type; a receiver and activity may share a name.
private fun PackageInfo.mergeComponents(
  manifests: List<FullManifestReader>,
  app: ApplicationInfo,
  resources: Lazy<Resources>,
  unresolvedFlags: MutableMap<ComponentInfo, ArchiveComponentFlags>
) {
  services = manifests.flatMap { it.declaredServices }.toComponentArray(app, resources, unresolvedFlags, services, ::ServiceInfo)
  activities = manifests.flatMap { it.declaredActivities }.toComponentArray(app, resources, unresolvedFlags, activities, ::ActivityInfo)
  receivers = manifests.flatMap { it.declaredReceivers }.toComponentArray(app, resources, unresolvedFlags, receivers, ::ActivityInfo)
  providers = manifests.flatMap { it.declaredProviders }.toComponentArray(app, resources, unresolvedFlags, providers, ::ProviderInfo)
  val allActivities = activities.orEmpty()
  if (allActivities.any { it.targetActivity != null }) {
    val byName = allActivities.associateBy { it.name }
    for ((index, alias) in allActivities.withIndex()) {
      val target = byName[alias.targetActivity] ?: continue
      val resolved = ActivityInfo(alias)
      resolved.processName = target.processName
      if (resolved.icon == 0) resolved.icon = target.icon
      unresolvedFlags.remove(alias)?.let { unresolvedFlags[resolved] = it }
      activities!![index] = resolved
    }
  }
}

private fun buildApplicationInfo(
  file: File,
  packageName: String,
  properties: Map<String, Any?>
): ApplicationInfo {
  return ApplicationInfo().apply {
    this.packageName = packageName
    name = (properties["name"] as? String)?.toPackageClassName(packageName)
    className = name
    processName = (properties["process"] as? String)?.toProcessName(packageName) ?: packageName
    sourceDir = file.path
    publicSourceDir = file.path
    minSdkVersion = properties["minSdkVersion"].asInt() ?: 0
    targetSdkVersion = properties["targetSdkVersion"].asInt() ?: 0
    if (OsUtils.atLeastS()) {
      compileSdkVersion = properties["compileSdkVersion"].asInt() ?: 0
    }
    properties["label"].asInt()?.let { labelRes = it }
    (properties["label"] as? String)?.let { nonLocalizedLabel = it }
    properties["icon"].asInt()?.let { icon = it }
    properties["theme"].asInt()?.let { theme = it }
  }
}

private inline fun <reified T : ComponentInfo> List<FullManifestReader.Component>.toComponentArray(
  appInfo: ApplicationInfo,
  resources: Lazy<Resources>,
  unresolvedFlags: MutableMap<ComponentInfo, ArchiveComponentFlags>,
  existing: Array<T>?,
  create: () -> T
): Array<T> {
  val result = existing.orEmpty().toMutableList()
  val names = result.mapTo(mutableSetOf()) { it.name }
  filter { names.add(it.name.toPackageClassName(appInfo.packageName)) }.mapTo(result) { component ->
    create().apply {
      applicationInfo = appInfo
      packageName = appInfo.packageName
      name = component.name.toPackageClassName(packageName)
      processName = component.process?.toProcessName(packageName) ?: appInfo.processName
      icon = component.icon
      val enabledValue = component.enabled
      val exportedValue = component.exported
      val manifestEnabled = if (enabledValue == null) true else enabledValue.asBoolean(resources)
      val manifestExported = when {
        exportedValue != null -> exportedValue.asBoolean(resources)
        this is ProviderInfo -> appInfo.targetSdkVersion.takeIf { it > 0 }?.let { it <= Build.VERSION_CODES.JELLY_BEAN }
        else -> component.hasIntentFilter
      }
      enabled = manifestEnabled ?: true
      exported = manifestExported ?: false
      if (manifestEnabled == null || manifestExported == null) {
        unresolvedFlags[this] = ArchiveComponentFlags(manifestEnabled, manifestExported)
      }
      metaData = component.metadata.toMetadataBundle(resources)
      if (this is ProviderInfo) authority = component.authorities
      if (this is ActivityInfo) targetActivity = component.targetActivity?.toPackageClassName(packageName)
    }
  }
  return result.toTypedArray()
}

private fun AndroidValue.asBoolean(resources: Lazy<Resources>): Boolean? = when (type) {
  TypedValue.TYPE_INT_BOOLEAN, TypedValue.TYPE_INT_DEC, TypedValue.TYPE_INT_HEX -> data != 0

  TypedValue.TYPE_REFERENCE -> runCatching {
    resources.value.getBoolean(data)
  }.getOrElse { failure ->
    if (failure !is Resources.NotFoundException) throw failure
    null
  }

  else -> null
}

private fun Map<String, FullManifestReader.MetadataValue>?.toMetadataBundle(resources: Lazy<Resources>): Bundle? {
  if (isNullOrEmpty()) return null
  return Bundle(size).apply {
    for ((name, entry) in this@toMetadataBundle) {
      val value = entry.value
      if (entry.resourceId) {
        putInt(name, value.data)
        continue
      }
      val resolved = if (value.type == TypedValue.TYPE_REFERENCE) {
        runCatching {
          TypedValue().also { resources.value.getValue(value.data, it, true) }
        }.getOrElse { failure ->
          if (failure !is Resources.NotFoundException) throw failure
          continue
        }
      } else {
        null
      }
      val data = resolved?.data ?: value.data
      when (resolved?.type ?: value.type) {
        TypedValue.TYPE_STRING -> putString(name, resolved?.string?.toString() ?: value.text)
        TypedValue.TYPE_INT_BOOLEAN -> putBoolean(name, data != 0)
        TypedValue.TYPE_FLOAT -> putFloat(name, Float.fromBits(data))
        in TypedValue.TYPE_FIRST_INT..TypedValue.TYPE_LAST_INT -> putInt(name, data)
      }
    }
  }
}

private fun String.toProcessName(packageName: String): String = if (startsWith(':')) packageName + this else this

private fun String.toPackageClassName(packageName: String): String {
  return when {
    startsWith(".") -> packageName + this
    "." in this -> this
    else -> "$packageName.$this"
  }
}

private fun Any?.asInt(): Int? {
  return when (this) {
    is Int -> this
    is Long -> toInt()
    is String -> toIntOrNull()
    else -> null
  }
}
