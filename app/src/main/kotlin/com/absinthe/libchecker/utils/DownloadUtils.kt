package com.absinthe.libchecker.utils

import com.absinthe.libchecker.compat.DnsCompat
import java.io.File
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.sink

object DownloadUtils {
  private val client by lazy {
    OkHttpClient.Builder()
      .apply {
        // Enables Encrypted Client Hello where the platform and network security config allow it.
        DnsCompat.echCapableDns?.let(::dns)
      }
      .build()
  }

  fun download(url: String, file: File, maximumBytes: Long) {
    val request = Request.Builder().url(url).build()
    try {
      client.newCall(request).execute().use { response ->
        check(response.isSuccessful) { "Download failed: HTTP ${response.code}" }
        check(response.body.contentLength() <= maximumBytes) { "Download is too large" }
        file.parentFile?.mkdirs()
        file.outputStream().use { output ->
          response.body.source().copyToLimited(output.sink(), maximumBytes.coerceAtLeast(0)) {
            error("Download is too large")
          }
          output.fd.sync()
        }
      }
    } catch (failure: Exception) {
      file.delete()
      throw failure
    }
  }
}
