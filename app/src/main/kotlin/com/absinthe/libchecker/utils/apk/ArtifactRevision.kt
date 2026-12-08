package com.absinthe.libchecker.utils.apk

import java.io.File

internal class ArtifactRevision private constructor(
  private val updateTime: Long,
  private val sources: List<Source>
) {
  val sourcePaths = sources.map { it.file.path }

  fun isCurrent(requireReadable: Boolean = true): Boolean = sources.isNotEmpty() && sources.all { (!requireReadable || it.readable) && it == Source(it.file) }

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
