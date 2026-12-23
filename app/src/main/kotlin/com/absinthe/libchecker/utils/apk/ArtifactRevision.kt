package com.absinthe.libchecker.utils.apk

import android.os.Build
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.DataOutput
import java.io.File

internal class ArtifactRevision private constructor(
  private val updateTime: Long,
  private val sources: List<Source>
) {
  val sourcePaths = sources.map { it.file.path }

  val isReadable get() = sources.isNotEmpty() && sources.all { it.readable }

  fun isCurrent(requireReadable: Boolean = true): Boolean = sources.isNotEmpty() && sources.all { (!requireReadable || it.readable) && it.matchesCurrent() }

  fun forEachFile(action: (File, Long) -> Unit) {
    for (source in sources) action(source.file, source.length)
  }

  fun writeTo(output: DataOutput) {
    output.writeInt(sources.size)
    for (source in sources) {
      output.writeUTF(source.file.path)
      output.writeLong(source.length)
      output.writeLong(source.modified)
    }
  }

  override fun equals(other: Any?): Boolean = other is ArtifactRevision && updateTime == other.updateTime && sources == other.sources

  override fun hashCode(): Int = 31 * updateTime.hashCode() + sources.hashCode()

  private data class Source(
    val file: File,
    val length: Long,
    val modified: Long,
    val readable: Boolean
  ) {
    fun matchesCurrent() = readMetadata(file) { size, time, accessible ->
      length == size && modified == time && readable == accessible
    }
  }

  companion object {
    // Read type, size and mtime together. Mode bits alone cannot establish access under SELinux.
    private inline fun <T> readMetadata(file: File, consume: (Long, Long, Boolean) -> T): T {
      if (Build.VERSION.SDK_INT >= 27) {
        try {
          val stat = Os.stat(file.path)
          val time = stat.st_mtim
          return consume(stat.st_size, time.tv_sec * 1000 + time.tv_nsec / 1_000_000, OsConstants.S_ISREG(stat.st_mode) && file.canRead())
        } catch (_: ErrnoException) {
          // Keep File semantics for missing or inaccessible optional members.
        }
      }
      return consume(file.length(), file.lastModified(), file.isFile && file.canRead())
    }

    private fun snapshot(file: File) = readMetadata(file) { size, time, readable -> Source(file, size, time, readable) }

    fun captureMatching(updateTime: Long, candidates: Map<File, Long>): ArtifactRevision {
      val matches = candidates.mapNotNull { (file, size) ->
        snapshot(file.absoluteFile).takeIf { it.readable && it.length == size }
      }
      return ArtifactRevision(updateTime, matches)
    }

    fun capture(updateTime: Long, files: List<File>) = ArtifactRevision(updateTime, files.map { snapshot(it.absoluteFile) })
  }
}
