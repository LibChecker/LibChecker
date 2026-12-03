package com.absinthe.libchecker.utils.apk

import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.utils.manifest.ManifestReader

internal fun IZipFile.readApkIdentity(): Map<String, String> {
  val manifest = getEntry("AndroidManifest.xml") ?: return emptyMap()
  val bytes = getInputStream(manifest).use { ManifestReader.getBytesFromInputStream(it, manifest.size) } ?: return emptyMap()
  return ManifestReader.getApkIdentity(bytes)
}

internal fun List<Map<String, String>>.isMatchingApkSet(packageName: String?): Boolean {
  val base = firstOrNull() ?: return false
  if (packageName.isNullOrBlank() || base["package"] != packageName || base.containsKey("split")) return false
  val splitNames = mutableSetOf<String>()
  return all { manifest ->
    manifest["package"] == packageName &&
      listOf("versionCode", "versionCodeMajor").all { attribute ->
        java.lang.Long.decode(manifest[attribute] ?: "0") ==
          java.lang.Long.decode(base[attribute] ?: "0")
      }
  } && drop(1).all { manifest ->
    val splitName = manifest["split"]
    !splitName.isNullOrBlank() && splitNames.add(splitName)
  }
}
