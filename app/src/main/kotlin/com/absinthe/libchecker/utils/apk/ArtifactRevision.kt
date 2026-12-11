package com.absinthe.libchecker.utils.apk

import java.io.DataOutput
import java.io.File

internal class ArtifactRevision private constructor(
  private val updateTime: Long,
  private val sources: List<Source>
) {
  val sourcePaths = sources.map { it.file.path }

  val isReadable get() = sources.isNotEmpty() && sources.all { it.readable }

  fun isCurrent(requireReadable: Boolean = true): Boolean = sources.isNotEmpty() && sources.all { (!requireReadable || it.readable) && it == Source(it.file) }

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
    val length: Long = file.length(),
    val modified: Long = file.lastModified(),
    val readable: Boolean = file.isFile && file.canRead()
  )

  companion object {
    fun capture(updateTime: Long, files: List<File>) = ArtifactRevision(updateTime, files.map { Source(it.absoluteFile) })
  }
}
