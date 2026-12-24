package com.absinthe.libchecker.utils.apk

import android.content.pm.PackageInfo
import android.util.Xml
import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.domain.app.model.AppFunctionInfo
import com.absinthe.libchecker.utils.extensions.declaredApkPaths
import com.absinthe.libchecker.utils.extensions.getVersionCode
import com.absinthe.libchecker.utils.manifest.ManifestReader
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import org.xmlpull.v1.XmlPullParser
import pxb.android.Res_value
import pxb.android.axml.AxmlReader
import pxb.android.axml.AxmlVisitor
import pxb.android.axml.NodeVisitor

/** Reads declarations rather than the privileged, device-specific AppFunction registry. */
internal object AppFunctionReader {
  fun read(packageInfo: PackageInfo, checkCancelled: () -> Unit = {}): List<AppFunctionInfo> {
    val paths = packageInfo.declaredApkPaths()
    val scan = Scan(checkCancelled, packageInfo)
    for (path in paths) {
      checkCancelled()
      readOptional { ZipFileCompat(path).use { scan.collect(path, it) } }
      if (scan.exceeded) return emptyList()
    }
    return scan.finish(paths)
  }

  /** Borrow each open member for declarations. The referenced assets can live in another member. */
  class Scan(private val checkCancelled: () -> Unit, private val fallback: PackageInfo? = null) {
    private val budget = ReadBudget()
    private val declarations = mutableMapOf<String, List<String>>()
    private val seen = mutableSetOf<String>()
    private val distinctAssets = hashSetOf<String>()
    var exceeded = false
      private set

    fun collect(path: String, zip: IZipFile) {
      if (exceeded) return
      checkCancelled()
      try {
        readOptional {
          val manifest = zip.getEntry("AndroidManifest.xml") ?: return@readOptional
          val bytes = zip.getInputStream(manifest).use { budget.read(it, size = manifest.size) }
          if (fallback != null) {
            // Without a readable base we can still recover declarations, but
            // neither the declaration nor its asset may come from another app.
            val identity = ManifestReader.getApkIdentity(bytes)
            if (identity["package"] != fallback.packageName) return@readOptional
            val version = fallback.getVersionCode()
            if (version != 0L && version != identity.apkVersionCode()) return@readOptional
            if (!seen.add(identity["split"].orEmpty())) return@readOptional
          }
          // A malformed declaration does not prevent this member from supplying assets.
          declarations[path] = emptyList()
          val names = readAssetNames(bytes)
          for (name in names) {
            distinctAssets.add(name)
            checkLimit(distinctAssets.size <= MAX_ASSETS)
          }
          declarations[path] = names
        }
      } catch (_: ScanLimitExceeded) {
        exceeded = true
      }
    }

    // Metadata visits splits in sorted order, but AppFunction overrides follow declaration order.
    fun finish(paths: List<String>, base: IZipFile? = null): List<AppFunctionInfo> {
      if (exceeded) return emptyList()
      val assets = linkedSetOf<String>()
      for (path in paths) {
        assets.addAll(declarations[path].orEmpty())
      }
      if (assets.isEmpty()) return emptyList()
      val functions = linkedMapOf<String, AppFunctionInfo>()
      fun readAssets(zip: IZipFile) {
        for (asset in assets) {
          readOptional {
            val entry = zip.getEntry("assets/$asset") ?: return@readOptional
            val bytes = zip.getInputStream(entry).use { budget.read(it, MAX_XML_BYTES, entry.size) }
            val parsed = readFunctions(bytes, functions)
            functions.clear()
            parsed.associateByTo(functions) { it.id }
          }
        }
      }
      try {
        for (path in paths) {
          if (path !in declarations) continue
          checkCancelled()
          readOptional {
            if (base != null && path == paths.first()) readAssets(base) else ZipFileCompat(path).use(::readAssets)
          }
        }
      } catch (_: ScanLimitExceeded) {
        return emptyList()
      }
      return functions.values.toList()
    }
  }

  internal fun readAssetNames(manifest: ByteArray): List<String> {
    val assets = mutableListOf<String>()
    fun propertyVisitor() = object : NodeVisitor() {
      var propertyName: String? = null
      var asset: String? = null

      override fun attr(ns: String?, name: String?, resourceId: Int, raw: String?, value: Res_value) {
        if (ns != "http://schemas.android.com/apk/res/android" || value.type != Res_value.TYPE_STRING) return
        when (name) {
          "name" -> propertyName = value.toString()
          "value" -> asset = value.toString()
        }
      }

      override fun end() {
        if (propertyName == "android.app.appfunctions" || propertyName == "android.app.appfunctions.v2") {
          asset?.splitToSequence(',')?.map(String::trim)?.filter {
            it.isNotBlank() && !it.startsWith('/') && it.split('/').none { part -> part == ".." }
          }?.forEach {
            checkLimit(it.length <= 1024 && assets.size < MAX_ASSETS)
            assets.add(it)
          }
        }
      }
    }
    AxmlReader(manifest).accept(object : AxmlVisitor() {
      override fun child(ns: String?, name: String?): NodeVisitor? {
        if (ns != null || name != "manifest") return null
        return object : NodeVisitor() {
          override fun child(ns: String?, name: String?): NodeVisitor? {
            if (ns != null || name != "application") return null
            return object : NodeVisitor() {
              override fun child(ns: String?, name: String?): NodeVisitor? {
                if (ns != null) return null
                if (name == "property") return propertyVisitor()
                if (name != "service") return null
                return object : NodeVisitor() {
                  override fun child(ns: String?, name: String?): NodeVisitor? {
                    return if (ns == null && name == "property") propertyVisitor() else null
                  }
                }
              }
            }
          }
        }
      }
    })
    return assets.distinct()
  }

  internal fun readFunctions(bytes: ByteArray, existing: Map<String, AppFunctionInfo> = emptyMap()): List<AppFunctionInfo> {
    checkLimit(bytes.size <= MAX_XML_BYTES)
    val parser = Xml.newPullParser()
    parser.setInput(bytes.inputStream(), null)
    val functions = LinkedHashMap(existing)
    var inFunction = false
    var id: String? = null
    var name: String? = null
    var description: String? = null
    var rootClosed = false
    while (parser.nextToken() != XmlPullParser.END_DOCUMENT) {
      require(parser.eventType != XmlPullParser.DOCDECL) { "AppFunction metadata must not contain a DTD" }
      if (parser.eventType == XmlPullParser.END_TAG && parser.depth == 1) rootClosed = true
      if (parser.eventType == XmlPullParser.END_TAG && parser.depth == 2 && inFunction) {
        id?.let { functionId ->
          val previous = functions[functionId]
          checkLimit(functionId.length <= 1024 && (name?.length ?: 0) <= 512 && (description?.length ?: 0) <= 4096)
          functions[functionId] = AppFunctionInfo(
            id = functionId,
            name = name ?: previous?.name ?: functionId.substringAfterLast('#'),
            description = description ?: previous?.description
          )
          checkFunctions(functions.values)
        }
        inFunction = false
      }
      if (parser.eventType == XmlPullParser.START_TAG) {
        when (parser.depth) {
          1 -> require(parser.name == "appfunctions")

          2 -> {
            inFunction = parser.name == "appfunction"
            id = null
            name = null
            description = null
          }

          3 -> if (inFunction) {
            when (parser.name) {
              "functionId", "function_id", "id" -> id = parser.nextText().trim().takeIf(String::isNotEmpty) ?: id
              "name" -> name = parser.nextText().trim().takeIf(String::isNotEmpty)
              "description" -> description = parser.nextText().trim().takeIf(String::isNotEmpty)
            }
          }
        }
      }
    }
    require(rootClosed) { "Incomplete AppFunction metadata" }
    return functions.values.toList()
  }

  // Bound both decompression work and the text/icons later rendered on the main thread.
  private const val MAX_ASSETS = 64
  private const val MAX_XML_BYTES = 512 * 1024
  private const val MAX_SCAN_BYTES = 8 * 1024 * 1024

  private fun checkFunctions(functions: Collection<AppFunctionInfo>) {
    checkLimit(functions.size <= 128)
    checkLimit(functions.sumOf { it.id.length + it.name.length + (it.description?.length ?: 0) } <= 64 * 1024)
  }

  internal class ReadBudget {
    private var remaining = MAX_SCAN_BYTES

    fun read(input: InputStream, entryLimit: Int = MAX_SCAN_BYTES, size: Long = -1): ByteArray {
      if (size >= 0) {
        checkLimit(size <= minOf(entryLimit, remaining))
        remaining -= size.toInt()
        val bytes = ByteArray(size.toInt())
        DataInputStream(input).readFully(bytes)
        checkLimit(input.read() == -1)
        return bytes
      }
      val output = ByteArrayOutputStream()
      val buffer = ByteArray(8192)
      while (true) {
        val available = minOf(entryLimit - output.size(), remaining)
        val count = input.read(buffer, 0, minOf(buffer.size, available + 1))
        if (count == -1) return output.toByteArray()
        checkLimit(count <= available)
        remaining -= count
        output.write(buffer, 0, count)
      }
    }
  }

  private class ScanLimitExceeded : IllegalArgumentException("AppFunction metadata exceeds scan limits")

  private fun checkLimit(condition: Boolean) {
    if (!condition) throw ScanLimitExceeded()
  }

  private inline fun readOptional(block: () -> Unit) {
    runCatching {
      block()
    }.getOrElse { e ->
      if (e is CancellationException) throw e
      if (e is ScanLimitExceeded) throw e
      if (e !is Exception) throw e
      // Missing or malformed metadata must not prevent other detail features from loading.
    }
  }
}
