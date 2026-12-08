package com.absinthe.libchecker.utils.apk

import com.absinthe.libchecker.LibCheckerApp
import com.absinthe.libchecker.api.ApiManager
import com.absinthe.libchecker.utils.apk.PreviewZipReader.Companion.EOCD_PROBE_BYTES
import com.absinthe.libchecker.utils.apk.PreviewZipReader.Companion.MAX_RANGE_BYTES
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.manifest.FullManifestReader
import com.absinthe.libraries.utils.manager.TimeRecorder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import timber.log.Timber

class ApkPreview internal constructor(
  val url: String,
  private val client: OkHttpClient,
  private val cacheDir: File
) {
  constructor(url: String) : this(url, ApiManager.okHttpClient, LibCheckerApp.app.cacheDir)

  private val httpUrl = url.toHttpUrlOrNull()
  private val activeCall = AtomicReference<Call?>()
  private val readMutex = Mutex()
  private var checkCancelled: () -> Unit = {}

  private suspend fun <T> cancellableRead(block: () -> T): T = readMutex.withLock {
    withContext(Dispatchers.IO) {
      readCancellableArchive(block)
    }
  }

  private suspend fun <T> readCancellableArchive(block: () -> T): T = coroutineScope {
    val context = currentCoroutineContext()
    checkCancelled = { context.ensureActive() }
    // Keep cancellation connected after headers arrive, including a blocked body read.
    val cancellation = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
      try {
        awaitCancellation()
      } finally {
        activeCall.get()?.cancel()
      }
    }
    try {
      runCatching {
        checkCancelled()
        block()
      }.getOrElse { e ->
        if (e !is Exception) throw e
        context.ensureActive()
        throw e
      }
    } finally {
      cancellation.cancel()
    }
  }

  suspend fun parse(): Result<ApkPreviewInfo> = runCatching {
    cancellableRead { parseArchive() }
  }.onFailure { failure ->
    if (failure is CancellationException || failure !is Exception) throw failure
  }

  internal suspend fun readManifestBytes(): ByteArray = cancellableRead {
    fetchArchive(fetchMetadata()).manifest
  }

  private fun parseArchive(): ApkPreviewInfo {
    if (httpUrl == null) {
      throw IllegalArgumentException("Invalid preview URL")
    }
    val recorder = TimeRecorder().apply { start() }
    val metadata = fetchMetadata()

    val archive = fetchArchive(metadata)
    checkCancelled()

    @Suppress("UNCHECKED_CAST")
    val manifestReader = FullManifestReader(archive.manifest, null)
    val manifestProperties = manifestReader.properties as Map<String, Any?>

    recorder.end()
    Timber.d("Parsed manifest preview in %s", recorder)
    Timber.d("Parsed manifest preview  %s", manifestProperties["minSdkVersion"])

    return ApkPreviewInfo(
      packageName = (manifestProperties["package"] as? String).orEmpty(),
      versionCode = (manifestProperties["versionCode"] as? String)?.toLong() ?: -1L,
      versionName = (manifestProperties["versionName"] as? String).orEmpty(),
      compileSdkVersion = (manifestProperties["compileSdkVersion"] as? String)?.toInt() ?: -1,
      targetSdkVersion = (manifestProperties["targetSdkVersion"] as? String)?.toInt() ?: -1,
      minSdkVersion = (manifestProperties["minSdkVersion"] as? String)?.toInt() ?: -1,
      packageSize = metadata.contentLength,
      abiSet = archive.nativeLibs.keys.toSet(),
      appProps = manifestReader.properties.map { it -> it.key to (it.value?.toString() ?: "") }.toMap(),
      nativeLibs = archive.nativeLibs,
      services = manifestReader.services,
      activities = manifestReader.activities,
      receivers = manifestReader.receivers,
      providers = manifestReader.providers,
      permissions = manifestReader.permissionList,
      metadata = manifestReader.previewMetadata
    )
  }

  private fun fetchArchive(metadata: FileMetadata): PreviewArchive {
    return runCatching {
      if (metadata.supportsRange && metadata.contentLength > 0) {
        readWithRanges(metadata.contentLength)
      } else {
        downloadFullArchive()
      }
    }.getOrElse { e ->
      if (e !is RangeNotSupportedException) throw e
      Timber.w("Falling back to full preview download")
      downloadFullArchive()
    }
  }

  private data class FileMetadata(val contentLength: Long, val supportsRange: Boolean)

  private fun fetchMetadata(): FileMetadata {
    if (httpUrl == null) {
      throw IllegalArgumentException("Invalid preview URL")
    }
    val isAwsPresignedUrl = httpUrl.queryParameterNames.any { it.startsWith("X-Amz-") }

    if (!isAwsPresignedUrl) {
      val headRequest = newRequestBuilder().head().build()
      val headResult = runCatching {
        executeRequest(headRequest)
      }.getOrElseRecoverable { e ->
        null
      }

      headResult?.use { response ->
        if (response.isSuccessful) {
          val contentLength = response.header("Content-Length")?.toLongOrNull() ?: -1L
          val supportsRange =
            response.header("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
          return FileMetadata(contentLength, supportsRange)
        }
        if (response.code != HttpURLConnection.HTTP_BAD_REQUEST &&
          response.code != HttpURLConnection.HTTP_UNAUTHORIZED &&
          response.code != HttpURLConnection.HTTP_FORBIDDEN &&
          response.code != HttpURLConnection.HTTP_BAD_METHOD &&
          response.code != HttpURLConnection.HTTP_NOT_IMPLEMENTED
        ) {
          error("Failed to fetch preview metadata with HEAD: ${response.code}")
        }
      }
    }

    executeRequest(newRequestBuilder().get().build()).use { response ->
      if (!response.isSuccessful) {
        error("Metadata request failed: ${response.code}")
      }
      val contentLength = response.body.contentLength()
      val supportsRange =
        response.header("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
      return FileMetadata(contentLength, supportsRange)
    }
  }

  private fun downloadFullArchive(): PreviewArchive {
    executeRequest(newRequestBuilder().get().build()).use { response ->
      check(response.code == HttpURLConnection.HTTP_OK) { "Full download failed: ${response.code}" }
      return processFullResponse(response)
    }
  }

  private fun processFullResponse(response: Response): PreviewArchive {
    val archive = File.createTempFile("apk-preview-", ".zip", cacheDir)
    try {
      response.body.byteStream().use { input ->
        archive.outputStream().use { output ->
          val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
          while (true) {
            checkCancelled()
            val count = input.read(buffer)
            if (count < 0) break
            output.write(buffer, 0, count)
          }
        }
      }
      return RandomAccessFile(archive, "r").use { file ->
        val tailStart = (file.length() - EOCD_PROBE_BYTES).coerceAtLeast(0)
        val tail = readRange(file, tailStart, file.length() - tailStart)
        PreviewZipReader(checkCancelled).read(file.length(), tail) { offset, length ->
          readRange(file, offset, length)
        }
      }
    } finally {
      archive.delete()
    }
  }

  private fun readRange(file: RandomAccessFile, offset: Long, length: Long): ByteArray {
    require(
      offset in 0..file.length() && length in 0..MAX_RANGE_BYTES.toLong() &&
        length <= file.length() - offset
    ) { "Invalid ZIP range" }
    checkCancelled()
    file.seek(offset)
    val bytes = ByteArray(length.toInt())
    var position = 0
    while (position < bytes.size) {
      checkCancelled()
      val count = minOf(DEFAULT_BUFFER_SIZE, bytes.size - position)
      file.readFully(bytes, position, count)
      position += count
    }
    return bytes
  }

  private fun readWithRanges(contentLength: Long): PreviewArchive {
    val rangeStart = (contentLength - EOCD_PROBE_BYTES).coerceAtLeast(0)
    val request = newRequestBuilder()
      .header("Range", "bytes=$rangeStart-")
      .build()
    val tail = executeRequest(request).use { response ->
      if (response.code == HttpURLConnection.HTTP_OK) return processFullResponse(response)
      if (response.code != HttpURLConnection.HTTP_PARTIAL) {
        throw RangeNotSupportedException("Tail request failed with code ${response.code}")
      }
      validateContentRange(response, rangeStart, contentLength - 1, contentLength)
      val bytes = readPreviewBytes(response.body.byteStream(), EOCD_PROBE_BYTES.toInt(), checkCancelled)
      require(bytes.size.toLong() == contentLength - rangeStart) { "Truncated tail response" }
      bytes
    }
    return runCatching {
      PreviewZipReader(checkCancelled).read(contentLength, tail) { offset, length ->
        downloadRange(offset, length, contentLength)
      }
    }.getOrElse { error ->
      if (error !is InvalidPreviewDirectory) throw error
      throw RangeNotSupportedException(error.message ?: "Unable to parse ZIP directory")
    }
  }

  private fun downloadRange(offset: Long, length: Long, archiveLength: Long): ByteArray {
    require(offset >= 0 && length in 0..MAX_RANGE_BYTES.toLong() && offset <= Long.MAX_VALUE - length) {
      "Invalid or excessive preview range"
    }
    if (length == 0L) {
      return ByteArray(0)
    }
    val end = offset + length - 1
    val request = newRequestBuilder()
      .header("Range", "bytes=$offset-$end")
      .build()

    executeRequest(request).use { response ->
      if (response.code != HttpURLConnection.HTTP_PARTIAL) {
        throw RangeNotSupportedException("Range request $offset-$end failed with code ${response.code}")
      }
      validateContentRange(response, offset, end, archiveLength)
      val bytes = readPreviewBytes(response.body.byteStream(), length.toInt(), checkCancelled)
      require(bytes.size.toLong() == length) { "Truncated range response" }
      return bytes
    }
  }

  private fun validateContentRange(response: Response, start: Long, end: Long, total: Long? = null) {
    val match = CONTENT_RANGE.matchEntire(response.header("Content-Range").orEmpty())
      ?: throw RangeNotSupportedException("Missing or invalid Content-Range")
    val actualStart = match.groupValues[1].toLongOrNull()
    val actualEnd = match.groupValues[2].toLongOrNull()
    val actualTotal = match.groupValues[3].toLongOrNull()
    if (actualStart != start || actualEnd == null || actualEnd < start || actualEnd != end ||
      (actualTotal != null && actualEnd >= actualTotal) ||
      (total != null && actualTotal != total)
    ) {
      throw RangeNotSupportedException("Unexpected Content-Range")
    }
  }

  private fun newRequestBuilder(): Request.Builder = Request.Builder()
    .url(httpUrl!!)
    .header("Accept-Encoding", "identity")

  private fun executeRequest(request: Request) = runCatching {
    checkCancelled()
    val call = client.newCall(request)
    activeCall.set(call)
    checkCancelled()
    call.execute()
  }.getOrElse { e ->
    when (e) {
      is SocketTimeoutException -> {
        checkCancelled()
        throw ApkPreviewNetworkException("Preview request timed out", e)
      }

      is IOException -> {
        checkCancelled()
        throw ApkPreviewNetworkException("Preview request failed", e)
      }

      else -> throw e
    }
  }

  private companion object {
    private val CONTENT_RANGE = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+|\\*)")
  }
}

data class ApkPreviewInfo(
  val packageName: String,
  val versionCode: Long,
  val versionName: String,
  val compileSdkVersion: Int,
  val targetSdkVersion: Int,
  val minSdkVersion: Int,
  val packageSize: Long,
  val abiSet: Set<Int>,
  val appProps: Map<String, String>,
  val nativeLibs: Map<Int, List<Pair<String, Int>>>,
  val services: List<String>,
  val activities: List<String>,
  val receivers: List<String>,
  val providers: List<String>,
  val permissions: List<String>,
  val metadata: Map<String, Any>
)

private class RangeNotSupportedException(message: String) : Exception(message)

private class ApkPreviewNetworkException(message: String, cause: Throwable? = null) : Exception(message, cause)
