package com.absinthe.libchecker.api.request

fun interface RulesDocumentRequest {
  /** Returns null only when the document exceeds the caller's byte budget. */
  suspend fun get(url: String, maxBytes: Int): ByteArray?
}
