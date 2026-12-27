package com.absinthe.libchecker.utils.manifest

import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.utils.manifest.ManifestReader.MAX_MANIFEST_BYTES
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Callable
import org.apache.commons.io.IOUtils
import pxb.android.Res_value
import pxb.android.axml.AxmlReader
import pxb.android.axml.AxmlVisitor
import pxb.android.axml.NodeVisitor
import timber.log.Timber

private inline fun <T> readManifestOrNull(read: () -> T): T? = runCatching(read).getOrElse { failure ->
  if (failure !is Exception) throw failure
  Timber.w(failure)
  null
}

internal fun readManifestBytes(input: InputStream?, entrySize: Long): ByteArray? {
  if (entrySize > MAX_MANIFEST_BYTES) return null
  return readManifestOrNull {
    requireNotNull(input)
    if (entrySize >= 0) {
      val bytes = ByteArray(entrySize.toInt())
      DataInputStream(input).readFully(bytes)
      bytes.takeIf { input.read() == -1 }
    } else {
      val output = ByteArrayOutputStream()
      val limit = MAX_MANIFEST_BYTES.toLong()
      if (IOUtils.copyLarge(input, output, 0, limit) == limit && input.read() != -1) {
        throw IOException("Manifest exceeds size limit")
      }
      output.toByteArray()
    }
  }
}

internal fun readArchiveManifest(apk: File?): ByteArray? = readManifestOrNull {
  ZipFileCompat(requireNotNull(apk)).use { zip ->
    val entry = zip.getEntry("AndroidManifest.xml") ?: return null
    if (entry.size > MAX_MANIFEST_BYTES) return null
    zip.getInputStream(entry).use { readManifestBytes(it, entry.size) }
  }
}

internal const val ANDROID_NS = "http://schemas.android.com/apk/res/android"

// AxmlReader owns the traversal stack and skips attributes below an unhandled child.
// Inline handlers keep primitive IDs unboxed and preserve both raw and typed values.
internal inline fun node(
  crossinline onAttr: (String?, String?, Int, String?, Res_value) -> Unit = { _, _, _, _, _ -> },
  crossinline onEnd: () -> Unit = {},
  crossinline onChild: (String?, String?) -> NodeVisitor? = { _, _ -> null }
): NodeVisitor = object : NodeVisitor() {
  override fun attr(ns: String?, name: String?, resourceId: Int, raw: String?, value: Res_value) = onAttr(ns, name, resourceId, raw, value)
  override fun end() = onEnd()
  override fun child(ns: String?, name: String?) = onChild(ns, name)
}

internal inline fun ByteArray.visitXml(crossinline root: (String?, String?) -> NodeVisitor?) {
  AxmlReader(this).accept(object : AxmlVisitor() {
    override fun child(ns: String?, name: String?) = root(ns, name)
  })
}

internal fun ByteArray?.visitManifest(root: () -> NodeVisitor) {
  if (this == null || size > MAX_MANIFEST_BYTES) return
  readManifestOrNull { visitXml { _, _ -> root() } }
}

// Strict reads must propagate malformed input so missing evidence remains unknown.
internal fun ByteArray.visitCheckedRoot(tag: String, visitor: NodeVisitor, requireRoot: Boolean = true) {
  validateBinaryXml(this)
  var seen = false
  visitXml { ns, name ->
    require(!seen && ns == null && name == tag) { "Invalid $tag root" }
    seen = true
    visitor
  }
  require(seen || !requireRoot) { "Missing $tag root" }
}

internal fun File.visitCheckedManifest(root: NodeVisitor) {
  val bytes = readArchiveManifest(this) ?: throw IOException("Cannot read AndroidManifest.xml")
  bytes.visitCheckedRoot("manifest", root)
}

internal fun renderResourceOrNull(render: Callable<CharSequence>): CharSequence? = runCatching {
  render.call()
}.getOrElse { failure ->
  if (failure !is Exception) throw failure
  Timber.e(failure.toString())
  null
}
