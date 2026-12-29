package com.absinthe.libchecker.domain.app.list.export

import android.content.pm.PackageInfo
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer

class BuildAppExportNativeLibrariesUseCase {

  operator fun invoke(packageInfo: PackageInfo): List<NativeLibraryExport> {
    val sourceLibs = NativeLibraryAnalyzer.getSourceLibs(
      packageInfo = packageInfo,
      includeNativeLibsDir = true,
      parseElf = false
    )

    return sourceLibs.flatMap { (abi, libs) ->
      libs.map { item ->
        NativeLibraryExport(
          abi = abi,
          name = item.name,
          path = "lib/$abi/${item.name}",
          size = item.size,
          sdk = null
        )
      }
    }.sortedWith(compareBy<NativeLibraryExport> { it.abi }.thenBy { it.name }.thenBy { it.path })
  }
}
