package com.absinthe.libchecker.domain.snapshot

import com.absinthe.libchecker.domain.app.detail.model.LibStringItem
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.utils.JsonUtil
import com.absinthe.libchecker.utils.dex.DexEntryInfo
import com.absinthe.libchecker.utils.dex.ResourceEntryInfo
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.Types
import java.io.IOException

internal object SnapshotJsonLists {
  val names = ListCodec(String::class.java)
  val items = ListCodec(LibStringItem::class.java)
  val dex = ListCodec(DexEntryInfo::class.java)
  val resources = ListCodec(ResourceEntryInfo::class.java)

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

  class ListCodec<T : Any>(type: Class<T>) {
    private val adapter = JsonUtil.moshi.adapter<List<T>>(Types.newParameterizedType(List::class.java, type))

    fun read(json: String?): List<T>? {
      if (json.isNullOrBlank()) return null
      if (json == "[]") return emptyList()
      return try {
        val values = adapter.fromJson(json) ?: return null
        val nullable: List<T?> = values
        values.takeUnless { null in nullable }
      } catch (_: IOException) {
        null
      } catch (_: JsonDataException) {
        null
      }
    }

    // Counts and detail/report rows must agree: both arrays must be readable.
    fun readPair(node: SnapshotDiffItem.DiffNode<String>, scanned: List<T>? = null): Pair<List<T>, List<T>>? {
      val current = readCurrent(node.new, scanned) ?: return null
      val previous = if (node.old == node.new) current else read(node.old) ?: return null
      return previous to current
    }

    // A malformed UTF-16 surrogate can become '?' when Okio writes UTF-8. Read the
    // encoded form for ambiguous strings, and on a failed write, to preserve the old diff.
    fun readCurrent(json: String?, scanned: List<T>?): List<T>? = if (scanned != null && !json.isNullOrEmpty() && '?' !in json && '\uFFFD' !in json) scanned else read(json)

    fun write(list: List<T>): String = try {
      if (list.isEmpty()) "[]" else adapter.toJson(list)
    } catch (e: Exception) {
      e.printStackTrace()
      ""
    }
  }
}
