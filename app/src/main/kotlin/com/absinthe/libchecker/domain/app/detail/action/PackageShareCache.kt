package com.absinthe.libchecker.domain.app.detail.action

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.ensureActive

internal object PackageShareCache {
  private val retention = TimeUnit.DAYS.toMillis(1)
  private val pending = mutableMapOf<String, Int>()

  fun publish(cacheDir: File, name: String, write: (File) -> Unit): File {
    require(File(name).name == name && name != "." && name != "..")
    prune(cacheDir)
    val directory = File(cacheDir, "shared_apk/${Uuid.random()}")
    check(directory.mkdirs()) { "Cannot create share directory" }
    val temporary = File(directory, ".partial")
    val target = File(directory, name)
    retain(directory.name)
    try {
      runCatching {
        write(temporary)
        check(temporary.length() > 0 && temporary.renameTo(target)) { "Cannot publish APK" }
        return target
      }.getOrElse { error ->
        directory.deleteRecursively()
        throw error
      }
    } finally {
      release(directory.name)
    }
  }

  fun resolve(cacheDir: File, id: String, name: String): File {
    require(Uuid.parseHexDash(id).toString() == id)
    require(File(name).name == name && File(name).extension in setOf("apk", "apks"))
    return File(cacheDir, "shared_apk/$id/$name")
  }

  @Synchronized
  fun retain(id: String) {
    pending[id] = (pending[id] ?: 0) + 1
  }

  @Synchronized
  fun release(id: String) {
    val count = pending[id] ?: return
    if (count == 1) pending.remove(id) else pending[id] = count - 1
  }

  fun prune(cacheDir: File, now: Long = Clock.System.now().toEpochMilliseconds()) {
    File(cacheDir, "shared_apk").listFiles().orEmpty().forEach { entry ->
      if (entry.lastModified() >= now - retention) return@forEach
      val expired = File(entry.parentFile, ".expired-${Uuid.random()}")
      val removed = synchronized(this) { entry.name !in pending && entry.renameTo(expired) }
      if (removed) expired.deleteRecursively()
    }
  }
}

internal fun InputStream.copyPackageTo(output: OutputStream, operation: CoroutineContext) {
  val buffer = ByteArray(64 * 1024)
  while (true) {
    operation.ensureActive()
    val count = read(buffer)
    if (count < 0) break
    output.write(buffer, 0, count)
  }
  operation.ensureActive()
}
