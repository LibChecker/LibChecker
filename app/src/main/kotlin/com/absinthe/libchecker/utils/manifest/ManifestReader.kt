package com.absinthe.libchecker.utils.manifest

import androidx.collection.ArrayMap
import com.absinthe.libchecker.domain.app.detail.model.StaticLibItem
import java.io.File
import java.io.IOException
import java.io.InputStream
import pxb.android.Res_value
import pxb.android.axml.NodeVisitor

internal object ManifestReader {
  const val MAX_MANIFEST_BYTES = 16 * 1024 * 1024

  fun getBytesFromInputStream(input: InputStream?, entrySize: Long = -1) = readManifestBytes(input, entrySize)

  fun readManifest(apk: File?) = readArchiveManifest(apk)

  fun getApkIdentity(bytes: ByteArray?): Map<String, String> {
    if (bytes == null || bytes.size > MAX_MANIFEST_BYTES) throw IOException("Invalid manifest size")
    val identity = ArrayMap<String, String>()
    val root = node(onAttr = { ns, name, _, _, value ->
      when (name) {
        "package", "split" -> {
          if (ns != null) return@node
          require(value.type == Res_value.TYPE_STRING) { "Invalid APK identity attribute" }
        }

        "versionCode", "versionCodeMajor" -> {
          if (ns != ANDROID_NS) return@node
          require(value.type == Res_value.TYPE_INT_DEC || value.type == Res_value.TYPE_INT_HEX) { "Invalid APK identity attribute" }
        }

        else -> return@node
      }
      require(identity.put(name, value.toString()) == null) { "Duplicate APK identity attribute" }
    })
    bytes.visitCheckedRoot("manifest", root, requireRoot = false)
    return identity
  }

  fun getManifestProperties(apk: File, demands: Array<String>) = getManifestProperties(readManifest(apk), demands)

  fun getManifestProperties(bytes: ByteArray?, demands: Array<String>): Map<String, Any?> {
    val result = ArrayMap<String, Any?>()
    bytes.visitManifest { manifestNode(result, demands) }
    return result
  }
}

internal object ApplicationReader {
  fun getManifestProperties(apk: File) = getManifestProperties(readArchiveManifest(apk))

  fun getManifestProperties(bytes: ByteArray?): Map<String, Any?> {
    val result = ArrayMap<String, Any?>()
    bytes.visitManifest { root(result) }
    return result
  }

  fun getCheckedManifestProperties(apk: File): Map<String, Any?> {
    val result = ArrayMap<String, Any?>()
    apk.visitCheckedManifest(root(result))
    return result
  }

  private fun root(result: ArrayMap<String, Any?>) = node { _, tag ->
    if (tag == "application") Attributes(result, null) else null
  }
}

// Res_value.toString() can return null for a missing string pool entry, despite Kotlin's non-null contract.
internal fun Res_value.manifestText(): String? = if (type == Res_value.TYPE_STRING && raw == null) null else toString()

// Root and application reapply their last matching attribute at end, after child writes.
// Projected uses-sdk and overlay only write at end. Full uses-sdk writes every value.
private enum class Write { EACH, LAST, EACH_AND_LAST }

private open class Attributes(
  private val result: ArrayMap<String, Any?>,
  private val demands: Array<String>?,
  private val write: Write = Write.EACH_AND_LAST
) : NodeVisitor() {
  private var lastName: String? = null
  private var lastValue: Any? = null

  override fun attr(ns: String?, name: String?, resourceId: Int, raw: String?, value: Res_value) {
    if (demands != null && name !in demands) return
    val parsed = if (value.type == Res_value.TYPE_REFERENCE) value.data else value.manifestText()
    if (name != null && (write == Write.EACH || (write == Write.EACH_AND_LAST && value.type != Res_value.TYPE_NULL))) {
      result[name] = parsed
    }
    lastName = name
    lastValue = parsed
  }

  override fun end() {
    val value = lastValue ?: return
    if (write != Write.EACH) lastName?.let { result[it] = value }
  }
}

internal fun manifestNode(result: ArrayMap<String, Any?>, demands: Array<String>?, full: FullManifestReader? = null): NodeVisitor = object : Attributes(result, demands) {
  override fun child(ns: String?, name: String?): NodeVisitor? = when (name) {
    "application" -> object : Attributes(result, demands) {
      override fun child(ns: String?, name: String?) = full?.applicationChild(ns, name)
    }

    "uses-sdk" -> Attributes(result, demands, if (full != null) Write.EACH else Write.LAST)

    "overlay" -> {
      result["overlay"] = true
      Attributes(result, demands, Write.LAST)
    }

    "uses-permission" -> full?.permission

    else -> null
  }
}

internal object HiddenPermissionsReader {
  fun getHiddenPermissions(apk: File): Map<String, Int> {
    val result = ArrayMap<String, Int>()
    readArchiveManifest(apk).visitManifest {
      var permission: String? = null
      var maxSdk: Int? = null
      val declaration = node(
        onAttr = { _, name, _, _, value ->
          if (name == "name" && value.type == Res_value.TYPE_STRING) permission = value.toString()
          if (name == "maxSdkVersion" && value.type == Res_value.TYPE_INT_DEC) maxSdk = value.data
        },
        onEnd = {
          permission?.let { key -> maxSdk?.let { result[key] = it } }
          permission = null
          maxSdk = null
        }
      )
      node { _, tag -> if (tag == "uses-permission") declaration else null }
    }
    return result
  }
}

internal object StaticLibraryReader {
  fun getStaticLibrary(apk: File): Map<String, StaticLibItem> {
    val result = ArrayMap<String, StaticLibItem>()
    readArchiveManifest(apk).visitManifest {
      node { _, tag ->
        if (tag != "application") return@node null
        node { _, child -> if (child == "uses-static-library") library(result) else null }
      }
    }
    return result
  }

  private fun library(result: ArrayMap<String, StaticLibItem>): NodeVisitor {
    var library: String? = null
    var version: Int? = null
    var digest: String? = null
    return node(
      onAttr = { _, name, _, _, value ->
        when (name) {
          "name" -> if (value.type == Res_value.TYPE_STRING) library = value.toString()
          "version" -> if (value.type == Res_value.TYPE_INT_DEC) version = value.data
          "certDigest" -> if (value.type == Res_value.TYPE_STRING) digest = value.toString()
        }
      },
      onEnd = {
        val key = library
        val number = version
        if (key != null && number != null) result[key] = StaticLibItem(key, number, requireNotNull(digest))
      }
    )
  }
}
