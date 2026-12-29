package com.absinthe.libchecker.utils.manifest

import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.utils.copyToLimited
import com.absinthe.libchecker.utils.manifest.ManifestReader.MAX_MANIFEST_BYTES
import io.github.libchecker.kapk.AndroidValue
import io.github.libchecker.kapk.BinaryXml
import io.github.libchecker.kapk.ParseResult
import io.github.libchecker.kapk.XmlAttribute
import io.github.libchecker.kapk.XmlElementVisitor
import io.github.libchecker.kapk.XmlName
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Callable
import kotlin.coroutines.cancellation.CancellationException
import okio.Buffer
import okio.source
import timber.log.Timber

private inline fun <T> readManifestOrNull(read: () -> T): T? = runCatching(read).getOrElse { failure ->
  if (failure !is Exception || failure is CancellationException) throw failure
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
      val output = Buffer()
      val limit = MAX_MANIFEST_BYTES.toLong()
      input.source().copyToLimited(output, limit) {
        throw IOException("Manifest exceeds size limit")
      }
      output.readByteArray()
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

internal inline fun node(
  crossinline onAttr: (String?, String, Int, String?, AndroidValue) -> Unit = { _, _, _, _, _ -> },
  crossinline onEnd: () -> Unit = {},
  crossinline onChild: (String?, String) -> XmlElementVisitor? = { _, _ -> null }
): XmlElementVisitor = object : XmlElementVisitor {
  override fun attribute(attribute: XmlAttribute) = with(attribute) {
    onAttr(name.namespace, name.local, resourceId ?: -1, raw, value)
  }

  override fun end() = onEnd()
  override fun child(name: XmlName) = onChild(name.namespace, name.local)
}

internal fun ByteArray.visitXml(
  checkCancelled: () -> Unit = {},
  onIncomplete: () -> Unit = {},
  validateStringPool: Boolean = false,
  root: (String?, String) -> XmlElementVisitor?
) {
  // Preserve a key with a broken optional string. Structural errors still fail strict reads.
  val result = BinaryXml.visitElements(this, checkCancelled, validateStringPool) { root(it.namespace, it.local) }
  when (result) {
    is ParseResult.Complete -> Unit
    is ParseResult.Partial -> onIncomplete()
    is ParseResult.Failure -> result.getOrThrow()
  }
}

internal fun ByteArray?.visitManifest(root: () -> XmlElementVisitor) {
  if (this == null || size > MAX_MANIFEST_BYTES) return
  readManifestOrNull { visitXml { _, _ -> root() } }
}

// Strict reads must propagate malformed input so missing evidence remains unknown.
internal fun ByteArray.visitCheckedRoot(
  tag: String,
  visitor: XmlElementVisitor,
  checkCancelled: () -> Unit = {},
  onIncomplete: () -> Unit = {}
) {
  visitXml(checkCancelled, onIncomplete, validateStringPool = true) { ns, name ->
    require(ns == null && name == tag) { "Invalid $tag root" }
    visitor
  }
}

internal fun File.visitCheckedManifest(root: XmlElementVisitor, checkCancelled: () -> Unit = {}, onIncomplete: () -> Unit = {}) {
  val bytes = readArchiveManifest(this) ?: throw IOException("Cannot read AndroidManifest.xml")
  bytes.visitCheckedRoot("manifest", root, checkCancelled, onIncomplete)
}

internal fun renderResourceOrNull(render: Callable<CharSequence>): CharSequence? = runCatching {
  render.call()
}.getOrElse { failure ->
  if (failure !is Exception || failure is CancellationException) throw failure
  Timber.e(failure.toString())
  null
}
