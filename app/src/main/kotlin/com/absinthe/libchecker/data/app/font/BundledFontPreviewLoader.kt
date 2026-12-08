package com.absinthe.libchecker.data.app.font

import android.graphics.Typeface
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.domain.app.detail.model.BundledFontPreview
import com.absinthe.libchecker.domain.app.detail.model.BundledFontPreviewSession
import com.absinthe.libchecker.utils.apk.font.BundledFontEntry
import com.absinthe.libchecker.utils.apk.font.BundledFontMetadata
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A sheet keeps one seekable font open so consecutive collection faces share the extraction. */
internal class BundledFontPreviewLoader(private val cacheDir: File) : BundledFontPreviewSession {
  private val mutex = Mutex()
  private var source: Pair<String, String>? = null
  private var openedFont: RandomAccessFile? = null

  override suspend fun load(entry: BundledFontEntry): BundledFontPreview = withContext(Dispatchers.IO) {
    mutex.withLock {
      runCatching {
        val key = entry.apkPath to entry.entryName
        val file = openedFont?.takeIf { source == key } ?: run {
          closeFile()
          extract(entry).also {
            openedFont = it
            source = key
          }
        }
        val metadata = BundledFontMetadata.read(file, entry.faceIndex)
        currentCoroutineContext().ensureActive()
        val typeface = metadata?.sample?.let {
          runCatching {
            file.seek(0)
            Typeface.Builder(file.fd).setTtcIndex(entry.faceIndex).build()
          }.getOrElse { failure ->
            if (failure !is RuntimeException) throw failure
            null
          }
        }
        BundledFontPreview(metadata, typeface)
      }.getOrElseRecoverable { e ->
        BundledFontPreview(null, null)
      }
    }
  }

  private suspend fun extract(entry: BundledFontEntry): RandomAccessFile = ZipFileCompat(entry.apkPath).use { zip ->
    val member = zip.getEntry(entry.entryName) ?: throw IOException("Missing font entry")
    if (member.size > MAX_FONT_BYTES) throw IOException("Font is too large")
    val path = File.createTempFile("font-preview-", ".tmp", cacheDir)
    try {
      val file = RandomAccessFile(path, "rw")
      runCatching {
        // Keep only the open descriptor. The kernel reclaims the file even if the app is killed.
        Files.delete(path.toPath())
        zip.getInputStream(member).use { input ->
          val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
          var size = 0L
          while (true) {
            currentCoroutineContext().ensureActive()
            val read = input.read(buffer)
            if (read < 0) break
            size += read
            if (size > MAX_FONT_BYTES) throw IOException("Font is too large")
            file.write(buffer, 0, read)
          }
        }
        file
      }.getOrElse { failure ->
        file.close()
        throw failure
      }
    } finally {
      Files.deleteIfExists(path.toPath())
    }
  }

  override suspend fun close() = withContext(NonCancellable + Dispatchers.IO) {
    mutex.withLock { closeFile() }
  }

  private fun closeFile() {
    openedFont?.close()
    openedFont = null
    source = null
  }

  private companion object {
    const val MAX_FONT_BYTES = 64L * 1024 * 1024
  }
}
