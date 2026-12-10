package com.absinthe.libchecker.utils

import com.absinthe.libchecker.compat.DnsCompat
import java.io.File
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.io.IOUtils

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
        response.body.byteStream().use { input ->
          file.outputStream().use { output ->
            val limit = maximumBytes.coerceAtLeast(0)
            val count = IOUtils.copyLarge(input, output, 0, limit)
            check(count < limit || input.read() == -1) { "Download is too large" }
            output.fd.sync()
          }
        }
      }
    } catch (failure: Exception) {
      file.delete()
      throw failure
    }
  }
}
