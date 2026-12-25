package com.absinthe.libchecker.utils.apk

import java.io.File
import java.io.RandomAccessFile

object ApkSignatureSchemeDetector {

  fun detect(apk: File): List<String> {
    if (!apk.exists() || !apk.canRead()) return emptyList()
    return buildList {
      RandomAccessFile(apk, "r").use { file ->
        val directory = file.zipDirectory() ?: return@use
        if (file.hasJarSignature(directory)) add("V1")
        val ids = file.readApkSigningBlockIds(directory.offset)
        if (APK_SIGNATURE_SCHEME_V2_BLOCK_ID in ids) add("V2")
        if (APK_SIGNATURE_SCHEME_V3_BLOCK_ID in ids) add("V3")
        if (APK_SIGNATURE_SCHEME_V31_BLOCK_ID in ids) add("V3.1")
        if (APK_SIGNATURE_SCHEME_V32_BLOCK_ID in ids) add("V3.2")
      }
      if (File("${apk.absolutePath}.idsig").exists()) add("V4")
    }
  }

  private fun RandomAccessFile.hasJarSignature(directory: ZipDirectory): Boolean {
    if (directory.size <= 0) return false
    withDirectoryWindow { bytes ->
      directory.walk(bytes, this) { _, start, end, _ ->
        if (bytes.isJarSignatureEntryName(start, end - start)) return true
      }
    }
    return false
  }

  private fun RandomAccessFile.readApkSigningBlockIds(centralDirOffset: Long): Set<Int> {
    if (centralDirOffset < APK_SIGNING_BLOCK_FOOTER_SIZE) {
      return emptySet()
    }

    val footer = bytesAt(centralDirOffset - APK_SIGNING_BLOCK_FOOTER_SIZE, APK_SIGNING_BLOCK_FOOTER_SIZE)
    if (!footer.matchesAscii(Long.SIZE_BYTES, APK_SIGNING_BLOCK_MAGIC)) {
      return emptySet()
    }

    val blockSize = footer.readLongLe(0)
    val totalSize = blockSize + Long.SIZE_BYTES
    if (
      blockSize < APK_SIGNING_BLOCK_FOOTER_SIZE || totalSize < 0 ||
      totalSize > centralDirOffset ||
      totalSize > MAX_APK_SIGNING_BLOCK_SIZE
    ) {
      return emptySet()
    }

    val block = bytesAt(centralDirOffset - totalSize, totalSize.toInt())
    if (block.readLongLe(0) != blockSize) {
      return emptySet()
    }

    val ids = mutableSetOf<Int>()
    var offset = Long.SIZE_BYTES
    val pairsEnd = block.size - APK_SIGNING_BLOCK_FOOTER_SIZE
    while (offset < pairsEnd) {
      if (offset + Long.SIZE_BYTES > pairsEnd) break
      val pairSize = block.readLongLe(offset)
      offset += Long.SIZE_BYTES
      if (pairSize < Integer.BYTES || pairSize > (pairsEnd - offset).toLong()) break
      ids += block.readUInt32Le(offset).toInt()
      offset += pairSize.toInt()
    }
    return ids
  }

  private fun ByteArray.isJarSignatureEntryName(offset: Int, length: Int): Boolean {
    return length >= META_INF_PREFIX.length && matchesAscii(offset, META_INF_PREFIX) &&
      (
        endsWithAsciiIgnoreCase(offset, length, ".RSA") ||
          endsWithAsciiIgnoreCase(offset, length, ".DSA") ||
          endsWithAsciiIgnoreCase(offset, length, ".EC")
        )
  }

  private fun ByteArray.endsWithAsciiIgnoreCase(offset: Int, length: Int, suffix: String): Boolean {
    if (length < suffix.length) {
      return false
    }
    val start = offset + length - suffix.length
    return suffix.indices.all { index ->
      (this[start + index].toInt() and 0xff).toAsciiUppercase() == suffix[index].code
    }
  }

  private fun Int.toAsciiUppercase(): Int {
    return if (this in ASCII_LOWERCASE_A..ASCII_LOWERCASE_Z) {
      this - ASCII_CASE_DISTANCE
    } else {
      this
    }
  }

  private const val APK_SIGNING_BLOCK_FOOTER_SIZE = 24
  private const val MAX_APK_SIGNING_BLOCK_SIZE = 32L * 1024L * 1024L
  private const val APK_SIGNATURE_SCHEME_V2_BLOCK_ID = 0x7109871a
  private const val APK_SIGNATURE_SCHEME_V3_BLOCK_ID = -262969152
  private const val APK_SIGNATURE_SCHEME_V31_BLOCK_ID = 0x1b93ad61
  private const val APK_SIGNATURE_SCHEME_V32_BLOCK_ID = 0x70e1c89f
  private const val ASCII_LOWERCASE_A = 0x61
  private const val ASCII_LOWERCASE_Z = 0x7a
  private const val ASCII_CASE_DISTANCE = 0x20
  private const val META_INF_PREFIX = "META-INF/"

  private const val APK_SIGNING_BLOCK_MAGIC = "APK Sig Block 42"
}
