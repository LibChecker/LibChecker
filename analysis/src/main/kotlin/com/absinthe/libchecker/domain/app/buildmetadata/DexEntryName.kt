package com.absinthe.libchecker.domain.app.buildmetadata

fun isDexEntryName(name: String): Boolean {
  val len = name.length
  if (len < 11 || !name.startsWith("classes") || !name.endsWith(".dex")) return false
  for (i in 7 until len - 4) {
    val c = name[i]
    if (c < '0' || c > '9') return false
  }
  return true
}
