package com.absinthe.libchecker.utils.apk.locale

import android.util.TypedValue
import com.absinthe.libchecker.utils.manifest.ANDROID_NS
import com.absinthe.libchecker.utils.manifest.node
import com.absinthe.libchecker.utils.manifest.visitCheckedRoot
import io.github.libchecker.kapk.AndroidValue
import java.util.IllformedLocaleException
import java.util.Locale

internal object PackagedLocaleXml {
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
    return if (id == -1 || id == 0) ns == ANDROID_NS && name == expectedName else id == expectedId
  }

  fun configReference(manifest: ByteArray): Int? {
    var id: Int? = null
    val application = node(onAttr = { ns, name, resourceId, _, value ->
      if (matches(ns, name, resourceId, "localeConfig", android.R.attr.localeConfig)) {
        require(id == null && value.type == TypedValue.TYPE_REFERENCE && value.data != 0)
        id = value.data
      }
    })
    manifest.visitCheckedRoot("manifest", node { ns, tag -> if (ns == null && tag == "application") application else null })
    return id
  }

  fun languages(bytes: ByteArray): Declarations {
    val tags = mutableSetOf<String>()
    val stringIds = mutableSetOf<Int>()
    var incomplete = false
    var defaultLocale: AndroidValue? = null
    var nameValue: AndroidValue? = null
    var duplicate = false
    val locale = node(
      onAttr = { ns, name, id, _, value ->
        if (matches(ns, name, id, "name", android.R.attr.name)) {
          if (nameValue != null) duplicate = true
          nameValue = value
        }
      },
      onEnd = {
        val value = nameValue
        val tag = if (value?.type == TypedValue.TYPE_STRING) value.text?.let(::canonicalLanguageTag) else null
        val canAdd = tags.size + stringIds.size < MAX_ENTRIES
        when {
          duplicate -> incomplete = true
          tag != null && (canAdd || tag in tags) -> tags.add(tag)
          value?.type == TypedValue.TYPE_REFERENCE && value.data != 0 && (canAdd || value.data in stringIds) -> stringIds.add(value.data)
          else -> incomplete = true
        }
        nameValue = null
        duplicate = false
      }
    )
    val root = node(onAttr = { ns, name, id, _, value ->
      if (matches(ns, name, id, "defaultLocale", android.R.attr.defaultLocale)) {
        if (defaultLocale != null) incomplete = true
        defaultLocale = value
      }
    }) { ns, tag -> if (ns == null && tag == "locale") locale else null }
    bytes.visitCheckedRoot("locale-config", root, onIncomplete = { incomplete = true })
    val value = defaultLocale
    val defaultTag = value?.takeIf { it.type == TypedValue.TYPE_STRING }?.text?.let(::canonicalLanguageTag)
    val defaultStringId = value?.takeIf { it.type == TypedValue.TYPE_REFERENCE && it.data != 0 }?.data
    if (value != null && defaultTag == null && defaultStringId == null) incomplete = true
    return Declarations(tags, stringIds, incomplete, defaultTag, defaultStringId)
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
