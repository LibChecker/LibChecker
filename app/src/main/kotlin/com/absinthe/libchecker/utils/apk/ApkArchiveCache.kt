package com.absinthe.libchecker.utils.apk

import com.absinthe.libchecker.constant.Constants
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import timber.log.Timber

/** Tracks imported copies and their staged splits until both the owner and all readers leave. */
internal object ApkArchiveCache {
  private class PreparedArchive {
    var owned = true
    var readers = 0
    val staged = mutableMapOf<File, MutableSet<String>>()
  }

  private val imports = mutableMapOf<File, PreparedArchive>()
  private val cleanup = Dispatchers.IO.asExecutor()
  private val importDirectory = Regex("apk-[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")

  // Directory creation and orphan sweeping share a lock. Retain/release never wait on disk IO.
  @Synchronized
  fun createImport(cacheDir: File): File {
    val directory = File(cacheDir, "apk-${UUID.randomUUID()}")
    if (!directory.mkdir()) throw IOException("Unable to create APK cache directory")
    val file = File(directory, Constants.TEMP_PACKAGE)
    synchronized(imports) { imports[file] = PreparedArchive() }
    return file
  }

  fun retain(file: File): Closeable {
    synchronized(imports) {
      checkNotNull(imports[file]) { "APK import already released" }.readers++
    }
    val closed = AtomicBoolean()
    return Closeable {
      if (closed.compareAndSet(false, true)) release(file, reader = true, synchronous = false)
    }
  }

  fun releaseOwner(file: File, synchronous: Boolean = false) {
    release(file, reader = false, synchronous = synchronous)
  }

  private fun release(file: File, reader: Boolean, synchronous: Boolean) {
    val staged = synchronized(imports) {
      val archive = imports[file] ?: return
      if (reader) archive.readers-- else archive.owned = false
      if (archive.owned || archive.readers != 0) return
      imports.remove(file)
      archive.staged
    }
    fun discard() {
      staged.forEach { (directory, names) -> ApkArchiveStager.discardInactive(directory, names) }
      deleteImport(file)
    }
    if (synchronous) discard() else cleanup.execute { discard() }
  }

  fun trackStagedDirectory(file: File, directory: File, names: Collection<String>) {
    synchronized(imports) {
      imports[file]?.staged?.getOrPut(directory) { mutableSetOf() }?.addAll(names)
    }
  }

  fun isStagedDirectoryActive(directory: File): Boolean = synchronized(imports) {
    imports.values.any { directory in it.staged }
  }

  @Synchronized
  fun removeOrphanImports(cacheDir: File) {
    cacheDir.listFiles().orEmpty().forEach { directory ->
      if (!importDirectory.matches(directory.name) || !directory.isDirectory) return@forEach
      if (Files.isSymbolicLink(directory.toPath())) return@forEach
      val file = File(directory, Constants.TEMP_PACKAGE)
      if (synchronized(imports) { file !in imports }) deleteImport(file)
    }
  }

  private fun deleteImport(file: File) {
    runCatching {
      if (file.exists() && !file.delete()) {
        Timber.w("Unable to delete cached APK")
        return
      }
      // Preserve unrelated files, including unexpected siblings in an orphan directory.
      file.parentFile?.delete()
    }.onFailure { e ->
      if (e !is SecurityException) throw e
      Timber.w(e, "Unable to delete cached APK")
    }
  }
}
