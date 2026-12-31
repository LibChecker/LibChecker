package com.absinthe.libchecker.domain.snapshot

import com.absinthe.libchecker.domain.app.detail.model.LibStringItem
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.utils.dex.DexEntryInfo
import com.absinthe.libchecker.utils.dex.ResourceEntryInfo
import com.absinthe.libchecker.utils.legacyJsonText
import com.absinthe.libchecker.utils.persistedJson
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

object SnapshotJsonLists {
  // Every optional list field declares its own default. No implicit null
  // tracking is needed for these high-volume reads.
  private val reader = Json(persistedJson) { explicitNulls = true }
  val names = ListCodec(String.serializer())
  val items = ListCodec(LibStringItem.serializer())
  val dex = ListCodec(DexEntryInfo.serializer())
  val resources = ListCodec(ResourceEntryInfo.serializer())

  // Component and permission names are usually plain ASCII. The general adapter owns
  // escaping, nulls and Unicode; the fast path emits exactly the same compact JSON.
  fun writeNames(values: List<String>): String {
    if (values.isEmpty()) return "[]"
    var length = 1L
    for (value in values) {
      @Suppress("SENSELESS_COMPARISON")
      if (value == null || value.any { it < ' ' || it > '~' || it == '"' || it == '\\' }) return names.write(values)
      length += value.length + 3L
    }
    if (length > Int.MAX_VALUE) return names.write(values)
    return buildString(length.toInt()) {
      append('[')
      values.forEachIndexed { index, value ->
        if (index > 0) append(',')
        append('"').append(value).append('"')
      }
      append(']')
    }
  }

  class ListCodec<T : Any> internal constructor(type: KSerializer<T>) {
    private val adapter = ListSerializer(type)

    fun read(json: String?): List<T>? {
      if (json.isNullOrBlank()) return null
      if (json == "[]") return emptyList()
      return try {
        reader.decodeFromString(adapter, json)
      } catch (_: IllegalArgumentException) {
        null
      }
    }

    // Counts and detail/report rows must agree: both arrays must be readable.
    internal fun readPair(node: SnapshotDiffItem.DiffNode<String>, scanned: List<T>? = null): Pair<List<T>, List<T>>? {
      val current = readCurrent(node.new, scanned) ?: return null
      val previous = if (node.old == node.new) current else read(node.old) ?: return null
      return previous to current
    }

    // A malformed UTF-16 surrogate can become '?' when Okio writes UTF-8. Read the
    // encoded form for ambiguous strings, and on a failed write, to preserve the old diff.
    fun readCurrent(json: String?, scanned: List<T>?): List<T>? = if (scanned != null && !json.isNullOrEmpty() && '?' !in json && '\uFFFD' !in json) scanned else read(json)

    fun write(list: List<T>): String = try {
      if (list.isEmpty()) "[]" else persistedJson.encodeToString(adapter, list).legacyJsonText()
    } catch (_: IllegalArgumentException) {
      ""
    }
  }
}
