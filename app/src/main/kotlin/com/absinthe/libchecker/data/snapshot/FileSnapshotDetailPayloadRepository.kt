package com.absinthe.libchecker.data.snapshot

import com.absinthe.libchecker.domain.snapshot.detail.repository.SnapshotDetailPayloadRepository
import com.absinthe.libchecker.domain.snapshot.detail.repository.SnapshotDetailTooLargeException
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.utils.JsonUtil
import java.io.File
import java.io.IOException
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import okio.Buffer
import okio.ForwardingSink
import okio.buffer
import okio.sink

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
class FileSnapshotDetailPayloadRepository(
  private val directory: File
) : SnapshotDetailPayloadRepository {
  private val mutex = Mutex()

  override suspend fun save(item: SnapshotDiffItem): String = withContext(Dispatchers.IO) {
    mutex.withLock {
      directory.mkdirs()
      check(directory.isDirectory) { "Cannot create snapshot detail cache" }
      // Retain recent payloads for activity/process recreation, including concurrent detail pages.
      val cutoff = Clock.System.now().toEpochMilliseconds() - RETENTION_MILLIS
      directory.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
      val id = Uuid.random().toString()
      val file = File(directory, id)
      runCatching {
        object : ForwardingSink(file.sink()) {
          private var written = 0L
          override fun write(source: Buffer, byteCount: Long) {
            if (byteCount > MAX_CACHE_BYTES - written) throw SnapshotDetailTooLargeException()
            super.write(source, byteCount)
            written += byteCount
          }
        }.buffer().use { JsonUtil.json.encodeToStream(item, it.outputStream()) }
        val olderFiles = directory.listFiles().orEmpty().filter { it != file }.sortedBy { it.lastModified() }
        var bytes = olderFiles.sumOf { it.length() } + file.length()
        var count = olderFiles.size + 1
        for (old in olderFiles) {
          if (bytes <= MAX_CACHE_BYTES && count <= MAX_CACHE_FILES) break
          val size = old.length()
          check(old.delete()) { "Cannot prune snapshot detail cache" }
          bytes -= size
          count--
        }
        id
      }.getOrElse { e ->
        if (e !is Exception) throw e
        file.delete()
        throw e
      }
    }
  }

  override suspend fun load(id: String): SnapshotDiffItem? = withContext(Dispatchers.IO) {
    mutex.withLock {
      if (!ID_PATTERN.matches(id)) return@withContext null
      val file = File(directory, id)
      if (!file.isFile) return@withContext null
      try {
        file.inputStream().use { JsonUtil.json.decodeFromStream<SnapshotDiffItem>(it) }
      } catch (failure: SerializationException) {
        throw IOException("Invalid snapshot detail payload", failure)
      }
    }
  }

  internal companion object {
    private val ID_PATTERN = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private const val RETENTION_MILLIS = 7L * 24 * 60 * 60 * 1000
    const val MAX_CACHE_BYTES = 32L * 1024 * 1024
    const val MAX_CACHE_FILES = 64
  }
}
