package com.absinthe.libchecker.utils.apk

import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.utils.manifest.ManifestReader

internal fun IZipFile.readApkIdentity(): Map<String, String> {
  val manifest = getEntry("AndroidManifest.xml") ?: return emptyMap()
  val bytes = getInputStream(manifest).use { ManifestReader.getBytesFromInputStream(it, manifest.size) } ?: return emptyMap()
  return ManifestReader.getApkIdentity(bytes)
}

internal fun Map<String, String>.apkVersionCode(): Long {
  val minor = java.lang.Long.decode(get("versionCode") ?: "0")
  val major = java.lang.Long.decode(get("versionCodeMajor") ?: "0")
  return (major shl 32) or (minor and 0xffffffffL)
}

internal class ApkSetIdentity(private val packageName: String?, private val base: Map<String, String>) {
  private val seen = mutableSetOf<String>()

  fun accept(split: Map<String, String>): Boolean = listOf(base, split).isMatchingApkSet(packageName) && seen.add(split.getValue("split"))
}

internal fun List<Map<String, String>>.isMatchingApkSet(packageName: String?): Boolean {
  val base = firstOrNull() ?: return false
  if (packageName.isNullOrBlank() || base["package"] != packageName || base.containsKey("split")) return false
  val splitNames = mutableSetOf<String>()
  return all { manifest ->
    manifest["package"] == packageName && manifest.apkVersionCode() == base.apkVersionCode()
  } && drop(1).all { manifest ->
    val splitName = manifest["split"]
    !splitName.isNullOrBlank() && splitNames.add(splitName)
  }
}
