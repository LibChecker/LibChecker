package com.absinthe.libchecker.utils.dex

import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import com.android.tools.smali.dexlib2.dexbacked.ZipDexContainer
import java.io.File

internal fun openDexArchive(file: File): IZipFile = runCatching {
  ZipFileCompat(file)
}.getOrElse { failure ->
  if (failure !is Exception) throw failure
  throw ZipDexContainer.NotAZipFileException()
}
