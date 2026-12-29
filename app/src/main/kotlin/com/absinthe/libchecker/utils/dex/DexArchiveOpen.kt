package com.absinthe.libchecker.utils.dex

import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import java.io.File

internal fun openDexArchive(file: File): IZipFile = ZipFileCompat(file)
