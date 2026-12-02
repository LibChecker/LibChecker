package com.absinthe.libchecker.utils.apk.font

import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.utils.apk.isMatchingApkSet
import com.absinthe.libchecker.utils.manifest.ManifestReader
import java.io.DataInputStream
import java.io.IOException

data class BundledFontEntry(val apkPath: String, val entryName: String, val faceIndex: Int)

internal class BundledFontScanner(
  private val packageName: String?,
  basePath: String,
  baseZip: IZipFile,
  private val checkCancelled: () -> Unit
) {
  private val baseIdentity by lazy(LazyThreadSafetyMode.NONE) { baseZip.readIdentity() }
  private val splitNames = mutableSetOf<String>()
  private val fonts = findFonts(basePath, baseZip, MAX_FACES).toMutableList()
  val entries: List<BundledFontEntry> get() = fonts

  fun scanSplit(path: String, zip: IZipFile) {
    val splitFonts = findFonts(path, zip, MAX_FACES - fonts.size)
    if (splitFonts.isEmpty()) return
    val split = zip.readIdentity()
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
      if (entry.isDirectory || EXTENSIONS.none { name.endsWith(it, ignoreCase = true) } || name in names) continue
      try {
        DataInputStream(zip.getInputStream(entry)).use { it.readFully(header) }
      } catch (_: IOException) {
        continue
      }
      val count = BundledFontMetadata.faceCount(header).coerceAtMost(limit - size)
      if (count == 0) continue
      names.add(name)
      repeat(count) { add(BundledFontEntry(path, name, it)) }
    }
  }

  private fun IZipFile.readIdentity(): Map<String, String> {
    val manifest = getEntry("AndroidManifest.xml") ?: return emptyMap()
    val bytes = getInputStream(manifest).use { ManifestReader.getBytesFromInputStream(it, manifest.size) } ?: return emptyMap()
    return ManifestReader.getApkIdentity(bytes)
  }

  private companion object {
    val EXTENSIONS = arrayOf(".ttf", ".otf", ".ttc", ".otc")
    const val MAX_FACES = 2048
  }
}
