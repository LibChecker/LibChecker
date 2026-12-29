package com.absinthe.libchecker.compat

import java.io.Closeable
import java.io.InputStream
import java.util.Enumeration
import java.util.zip.ZipEntry

interface IZipFile : Closeable {
  // Only opt in when STORED streams can skip bytes without reading them.
  val supportsStoredReads: Boolean get() = false

  fun getZipEntries(): Enumeration<out ZipEntry>

  fun getInputStream(entry: ZipEntry): InputStream

  fun getEntry(name: String): ZipEntry?
}
