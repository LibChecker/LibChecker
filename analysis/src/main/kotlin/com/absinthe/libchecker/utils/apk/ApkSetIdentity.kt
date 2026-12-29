package com.absinthe.libchecker.utils.apk

// Match Long.decode for decimal, signed hexadecimal and leading-zero octal manifest values.
private fun decodeVersionPart(value: String): Long {
  val negative = value.startsWith('-')
  val start = if (negative || value.startsWith('+')) 1 else 0
  val radix: Int
  val offset: Int
  when {
    value.startsWith("0x", start) || value.startsWith("0X", start) -> {
      radix = 16
      offset = start + 2
    }

    value.getOrNull(start) == '#' -> {
      radix = 16
      offset = start + 1
    }

    value.getOrNull(start) == '0' && value.length > start + 1 -> {
      radix = 8
      offset = start + 1
    }

    else -> return value.toLong()
  }
  val digits = value.substring(offset)
  if (digits.startsWith('-') || digits.startsWith('+')) throw NumberFormatException("Misplaced sign")
  return (if (negative) "-$digits" else digits).toLong(radix)
}

fun Map<String, String>.apkVersionCode(): Long {
  val minor = decodeVersionPart(get("versionCode") ?: "0")
  val major = decodeVersionPart(get("versionCodeMajor") ?: "0")
  return (major shl 32) or (minor and 0xffffffffL)
}

class ApkSetIdentity(private val packageName: String?, private val base: Map<String, String>) {
  private val seen = mutableSetOf<String>()

  fun accept(split: Map<String, String>): Boolean = listOf(base, split).isMatchingApkSet(packageName) && seen.add(split.getValue("split"))
}

fun List<Map<String, String>>.isMatchingApkSet(packageName: String?): Boolean {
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
