package com.absinthe.libchecker.utils.apk.font

import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.utils.apk.isMatchingApkSet
import com.absinthe.libchecker.utils.apk.readApkIdentity
import java.io.DataInputStream
import java.io.IOException

data class BundledFontEntry(val apkPath: String, val entryName: String, val faceIndex: Int)

internal class BundledFontScanner(
  private val packageName: String?,
  basePath: String,
  baseZip: IZipFile,
  private val checkCancelled: () -> Unit
) {
  private val baseIdentity by lazy(LazyThreadSafetyMode.NONE) { baseZip.readApkIdentity() }
  private val splitNames = mutableSetOf<String>()
  private val fonts = findFonts(basePath, baseZip, MAX_FACES).toMutableList()
  val entries: List<BundledFontEntry> get() = fonts

  fun scanSplit(path: String, zip: IZipFile) {
    val splitFonts = findFonts(path, zip, MAX_FACES - fonts.size)
    if (splitFonts.isEmpty()) return
    val split = zip.readApkIdentity()
    if (listOf(baseIdentity, split).isMatchingApkSet(packageName) && splitNames.add(split.getValue("split"))) {
      fonts.addAll(splitFonts)
    }
  }

  private fun findFonts(path: String, zip: IZipFile, limit: Int): List<BundledFontEntry> = buildList {
    val header = ByteArray(12)
    val names = mutableSetOf<String>()
    val entries = zip.getZipEntries()
    for (entry in entries) {
      if (size == limit) break
      checkCancelled()
      val name = entry.name
      if (entry.isDirectory || !isFontName(name) || name in names) continue
      runCatching {
        DataInputStream(zip.getInputStream(entry)).use { it.readFully(header) }
      }.getOrElse { failure ->
        if (failure !is IOException) throw failure
        continue
      }
      val count = BundledFontMetadata.faceCount(header).coerceAtMost(limit - size)
      if (count == 0) continue
      names.add(name)
      repeat(count) { add(BundledFontEntry(path, name, it)) }
    }
  }

  companion object {
    fun isFontName(name: String): Boolean = name.length >= 4 && name[name.length - 4] == '.' && EXTENSIONS.any { name.endsWith(it, ignoreCase = true) }

    private val EXTENSIONS = arrayOf(".ttf", ".otf", ".ttc", ".otc")
    private const val MAX_FACES = 2048
  }
}
