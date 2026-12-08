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
import com.absinthe.libchecker.utils.apk.APKSParser
import com.absinthe.libchecker.utils.apk.XAPKParser
import com.absinthe.libchecker.utils.manifest.FullManifestReader
import com.absinthe.libchecker.utils.manifest.ManifestReader
import dev.rikka.tools.refine.Refine
import java.io.File
import pxb.android.Res_value
import timber.log.Timber

class GetArchivePackageInfoUseCase {

  operator fun invoke(file: File): PackageInfo? = read(file)?.packageInfo

  fun read(file: File): ArchivePackage? {
    val unresolvedFlags = mutableMapOf<ComponentInfo, ArchiveComponentFlags>()
    val packageInfo = getPackageArchiveInfo(file)
      ?: getManifestPackageInfo(file, unresolvedFlags)
      ?: getApksPackageInfo(file)
      ?: getXapkPackageInfo(file)
      ?: return null
    // GET_ACTIVITIES was requested. An empty archive must not trigger an installed-package lookup.
    if (packageInfo.activities == null) packageInfo.activities = emptyArray()
    return ArchivePackage(packageInfo, unresolvedFlags)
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
    val manifestReader = FullManifestReader(bytes, null)
    val properties = manifestReader.properties
    val isOverlay = properties["overlay"] == true
    // Android's package parser requires a base manifest even when opening just one split.
    if (!isOverlay && identity["split"].isNullOrBlank()) return null
    val appInfo = buildApplicationInfo(file, packageName, properties)
    val resources = lazy(LazyThreadSafetyMode.NONE) {
      runCatching {
        SystemServices.packageManager.getResourcesForApplication(appInfo)
      }.getOrElse { failure ->
        if (failure !is PackageManager.NameNotFoundException) throw failure
        Resources.getSystem()
      }
    }
    appInfo.metaData = manifestReader.metadata.toMetadataBundle(resources)

    return PackageInfo().apply {
      this.packageName = packageName
      versionName = properties["versionName"] as? String
      val minor = identity["versionCode"]?.let(java.lang.Long::decode)?.toInt() ?: 0
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val major = identity["versionCodeMajor"]?.let(java.lang.Long::decode) ?: 0L
        longVersionCode = (major shl 32) or (minor.toLong() and 0xffffffffL)
      } else {
        versionCode = minor
      }
      sharedUserId = properties["sharedUserId"] as? String
      applicationInfo = appInfo
      requestedPermissions = manifestReader.permissionList.toTypedArray()
      requestedPermissionsFlags = IntArray(manifestReader.permissionList.size)
      services = manifestReader.declaredServices.toComponentArray(appInfo, resources, unresolvedFlags, ::ServiceInfo)
      activities = manifestReader.declaredActivities.toComponentArray(appInfo, resources, unresolvedFlags, ::ActivityInfo)
        .also { activities ->
          if (activities.any { it.targetActivity != null }) {
            val byName = activities.associateBy { it.name }
            for (alias in activities) {
              val target = byName[alias.targetActivity] ?: continue
              alias.processName = target.processName
              if (alias.icon == 0) alias.icon = target.icon
            }
          }
        }
      receivers = manifestReader.declaredReceivers.toComponentArray(appInfo, resources, unresolvedFlags, ::ActivityInfo)
      providers = manifestReader.declaredProviders.toComponentArray(appInfo, resources, unresolvedFlags, ::ProviderInfo)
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

data class ArchivePackage(val packageInfo: PackageInfo, val unresolvedFlags: Map<ComponentInfo, ArchiveComponentFlags>)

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
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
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
  create: () -> T
): Array<T> {
  return map { component ->
    create().apply {
      applicationInfo = appInfo
      packageName = appInfo.packageName
      name = component.name.toPackageClassName(packageName)
      processName = component.process?.toProcessName(packageName) ?: appInfo.processName
      icon = component.icon
      val manifestEnabled = if (component.enabled == null) true else component.enabled.asBoolean(resources)
      val manifestExported = when {
        component.exported != null -> component.exported.asBoolean(resources)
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
  }.toTypedArray()
}

private fun Res_value.asBoolean(resources: Lazy<Resources>): Boolean? = when (type) {
  Res_value.TYPE_INT_BOOLEAN, Res_value.TYPE_INT_DEC, Res_value.TYPE_INT_HEX -> data != 0

  Res_value.TYPE_REFERENCE -> runCatching {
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
      val value = entry.value()
      if (entry.resourceId()) {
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
        TypedValue.TYPE_STRING -> putString(name, resolved?.string?.toString() ?: value.raw)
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
