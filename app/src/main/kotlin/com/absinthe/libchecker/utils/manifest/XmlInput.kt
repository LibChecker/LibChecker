package com.absinthe.libchecker.utils.manifest

import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.utils.manifest.ManifestReader.MAX_MANIFEST_BYTES
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Callable
import java.util.function.Supplier
import org.apache.commons.io.IOUtils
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

internal fun visitManifest(bytes: ByteArray?, visitor: Supplier<NodeVisitor>) {
  if (bytes == null || bytes.size > MAX_MANIFEST_BYTES) return
  readManifestOrNull {
    AxmlReader(bytes).accept(object : AxmlVisitor() {
      override fun child(ns: String?, name: String?): NodeVisitor? = visitor.get()
    })
  }
}

// Unlike the best-effort display readers, a predicate must not treat an absent
// or partially parsed manifest as evidence that an attribute is missing.
internal fun visitCheckedManifest(apk: File, root: NodeVisitor) {
  val bytes = readArchiveManifest(apk) ?: throw IOException("Cannot read AndroidManifest.xml")
  validateBinaryXml(bytes)
  var visitedRoot = false
  AxmlReader(bytes).accept(object : AxmlVisitor() {
    override fun child(ns: String?, name: String?): NodeVisitor {
      require(!visitedRoot && ns == null && name == "manifest") { "Invalid manifest root" }
      visitedRoot = true
      return root
    }
  })
  require(visitedRoot) { "Missing manifest root" }
}

internal fun renderResourceOrNull(render: Callable<CharSequence>): CharSequence? = runCatching {
  render.call()
}.getOrElse { failure ->
  if (failure !is Exception) throw failure
  Timber.e(failure.toString())
  null
}
