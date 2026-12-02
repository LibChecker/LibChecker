package com.absinthe.libchecker.utils.apk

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
