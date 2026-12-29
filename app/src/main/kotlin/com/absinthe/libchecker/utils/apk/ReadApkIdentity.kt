package com.absinthe.libchecker.utils.apk

import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.utils.manifest.ManifestReader

internal fun IZipFile.readApkIdentity(): Map<String, String> {
  val manifest = getEntry("AndroidManifest.xml") ?: return emptyMap()
  val bytes = getInputStream(manifest).use { ManifestReader.getBytesFromInputStream(it, manifest.size) } ?: return emptyMap()
  return ManifestReader.getApkIdentity(bytes)
}
