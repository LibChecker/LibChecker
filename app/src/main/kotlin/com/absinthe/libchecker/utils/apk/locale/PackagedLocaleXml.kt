package com.absinthe.libchecker.utils.apk.locale

import com.absinthe.libchecker.utils.manifest.validateBinaryXml
import java.util.IllformedLocaleException
import java.util.Locale
import pxb.android.Res_value
import pxb.android.axml.AxmlReader
import pxb.android.axml.AxmlVisitor
import pxb.android.axml.NodeVisitor

internal object PackagedLocaleXml {
  private const val ANDROID = "http://schemas.android.com/apk/res/android"
  private const val MAX_ENTRIES = 4096

  data class Declarations(
    val tags: Set<String>,
    val stringIds: Set<Int>,
    val incomplete: Boolean,
    val defaultTag: String? = null,
    val defaultStringId: Int? = null
  )

  private fun matches(ns: String?, name: String?, id: Int, expectedName: String, expectedId: Int): Boolean {
    // AAPT2 can strip XML namespaces while keeping the framework attribute ID.
    return if (id == -1 || id == 0) ns == ANDROID && name == expectedName else id == expectedId
  }

  fun configReference(manifest: ByteArray): Int? {
    var id: Int? = null
    readRoot(
      manifest,
      "manifest",
      object : NodeVisitor() {
        override fun child(ns: String?, name: String?): NodeVisitor? {
          if (ns != null || name != "application") return null
          return object : NodeVisitor() {
            override fun attr(ns: String?, name: String?, resourceId: Int, raw: String?, value: Res_value) {
              if (!matches(ns, name, resourceId, "localeConfig", android.R.attr.localeConfig)) return
              require(id == null && value.type == Res_value.TYPE_REFERENCE && value.data != 0)
              id = value.data
            }
          }
        }
      }
    )
    return id
  }

  fun languages(bytes: ByteArray): Declarations {
    val tags = mutableSetOf<String>()
    val stringIds = mutableSetOf<Int>()
    var incomplete = false
    var defaultLocale: Res_value? = null
    readRoot(
      bytes,
      "locale-config",
      object : NodeVisitor() {
        override fun attr(ns: String?, name: String?, resourceId: Int, raw: String?, value: Res_value) {
          if (matches(ns, name, resourceId, "defaultLocale", android.R.attr.defaultLocale)) {
            if (defaultLocale != null) incomplete = true
            defaultLocale = value
          }
        }

        override fun child(ns: String?, name: String?): NodeVisitor? {
          if (ns != null || name != "locale") return null
          return object : NodeVisitor() {
            var nameValue: Res_value? = null
            var duplicate = false
            override fun attr(ns: String?, name: String?, resourceId: Int, raw: String?, value: Res_value) {
              if (!matches(ns, name, resourceId, "name", android.R.attr.name)) return
              if (nameValue != null) duplicate = true
              nameValue = value
            }

            override fun end() {
              val value = nameValue
              val tag = if (value?.type == Res_value.TYPE_STRING) canonicalLanguageTag(value.toString()) else null
              val canAdd = tags.size + stringIds.size < MAX_ENTRIES
              when {
                duplicate -> incomplete = true
                tag != null && (canAdd || tag in tags) -> tags.add(tag)
                value?.type == Res_value.TYPE_REFERENCE && value.data != 0 && (canAdd || value.data in stringIds) -> stringIds.add(value.data)
                else -> incomplete = true
              }
            }
          }
        }
      }
    )
    val value = defaultLocale
    val defaultTag = value?.takeIf { it.type == Res_value.TYPE_STRING }?.let { canonicalLanguageTag(it.toString()) }
    val defaultStringId = value?.takeIf { it.type == Res_value.TYPE_REFERENCE && it.data != 0 }?.data
    if (value != null && defaultTag == null && defaultStringId == null) incomplete = true
    return Declarations(tags, stringIds, incomplete, defaultTag, defaultStringId)
  }

  private fun readRoot(bytes: ByteArray, root: String, visitor: NodeVisitor) {
    validateBinaryXml(bytes)
    var seen = false
    AxmlReader(bytes).accept(object : AxmlVisitor() {
      override fun child(ns: String?, name: String?): NodeVisitor {
        require(!seen && ns == null && name == root)
        seen = true
        return visitor
      }
    })
    require(seen)
  }
}

internal fun canonicalLanguageTag(value: String): String? {
  if (value.length !in 1..255 || value.any { it.code > 127 }) return null
  return runCatching {
    // Locale preserves variant case, but BCP 47 compares every subtag case-insensitively.
    Locale.Builder().setLanguageTag(value.lowercase(Locale.ROOT)).build().toLanguageTag()
  }.getOrElse { failure ->
    if (failure !is IllformedLocaleException) throw failure
    null
  }
}
