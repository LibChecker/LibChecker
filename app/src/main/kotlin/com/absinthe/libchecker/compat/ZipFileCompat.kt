package com.absinthe.libchecker.compat

import io.github.libchecker.kapk.Apk
import io.github.libchecker.kapk.ApkOptions
import io.github.libchecker.kapk.KapkZipFile
import java.io.File
import java.io.InputStream
import java.util.Enumeration
import java.util.zip.ZipEntry
import java.util.zip.ZipFile as JavaZipFile

class ZipFileCompat internal constructor(file: File, fallbackOptions: ApkOptions) : IZipFile {
  private val zipFile = openZipFile(file, fallbackOptions)

  constructor(file: File) : this(file, Apk.defaultOptions)

  override val supportsStoredReads: Boolean get() = zipFile.supportsStoredReads

  constructor(path: String) : this(File(path))

  override fun getZipEntries(): Enumeration<out ZipEntry> {
    return zipFile.getZipEntries()
  }

  override fun getInputStream(entry: ZipEntry): InputStream {
    return zipFile.getInputStream(entry)
  }

  override fun getEntry(name: String): ZipEntry? {
    return zipFile.getEntry(name)
  }

  override fun close() {
    zipFile.close()
  }

  private companion object {
    private fun openZipFile(file: File, fallbackOptions: ApkOptions): IZipFile {
      val javaZipFile = runCatching {
        JavaZipFile(file)
      }.getOrElse { javaZipFailure ->
        if (file.exists().not() || file.canRead().not()) {
          throw javaZipFailure
        }

        return runCatching {
          KapkZipFileDelegate(file, fallbackOptions)
        }.getOrElse { kapkFailure ->
          kapkFailure.addSuppressed(javaZipFailure)
          throw kapkFailure
        }
      }

      return JavaZipFileDelegate(javaZipFile)
    }
  }
}

private class JavaZipFileDelegate(
  private val javaZipFile: JavaZipFile
) : IZipFile {
  override val supportsStoredReads: Boolean get() = true

  override fun getZipEntries(): Enumeration<out ZipEntry> {
    return javaZipFile.entries()
  }

  override fun getInputStream(entry: ZipEntry): InputStream {
    return javaZipFile.getInputStream(entry)
  }

  override fun getEntry(name: String): ZipEntry? {
    return javaZipFile.getEntry(name)
  }

  override fun close() {
    javaZipFile.close()
  }
}

private class KapkZipFileDelegate(file: File, options: ApkOptions) : IZipFile {
  private val zip = KapkZipFile(file, options = options)

  override fun getZipEntries(): Enumeration<out ZipEntry> = zip.entries()

  override fun getInputStream(entry: ZipEntry): InputStream = zip.getInputStream(entry)

  override fun getEntry(name: String): ZipEntry? = zip.getEntry(name)

  override fun close() = zip.close()
}
