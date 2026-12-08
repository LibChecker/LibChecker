package com.absinthe.libchecker.utils.apk

internal fun ByteArray.indexOfSequence(sub: ByteArray, fromIndex: Int = 0): Int {
  if (sub.isEmpty()) return -1
  if (fromIndex < 0) return -1
  val max = this.size - sub.size
  if (max < fromIndex) return -1
  for (i in fromIndex..max) {
    var matched = true
    for (j in sub.indices) {
      if (this[i + j] != sub[j]) {
        matched = false
        break
      }
    }
    if (matched) return i
  }
  return -1
}
