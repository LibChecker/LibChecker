package com.absinthe.libchecker.domain.app

import android.content.pm.PackageInfo
import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.domain.app.buildmetadata.evidenceSplits
import com.absinthe.libchecker.domain.app.buildmetadata.visitEvidenceSplits
import com.absinthe.libchecker.utils.dex.DexArchiveScanner
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import java.io.File

internal sealed class AnalysisSource(val info: PackageInfo) {
  class Installed(info: PackageInfo) : AnalysisSource(info)
  class Archive(info: PackageInfo) : AnalysisSource(info)
  class Preview(info: PackageInfo) : AnalysisSource(info)

  fun findClasses(patterns: Set<String>, checkCancelled: () -> Unit, onIncomplete: () -> Unit): Set<String> {
    if (this is Preview || patterns.isEmpty()) return emptySet()
    val path = info.applicationInfo?.sourceDir ?: run {
      onIncomplete()
      return emptySet()
    }
    val found = mutableSetOf<String>()
    fun scan(zip: IZipFile, remaining: List<String>) {
      found += DexArchiveScanner.scanDexClasses(zip, remaining, hasAny = false, checkCancelled = checkCancelled, onFailure = { onIncomplete() })
    }
    runCatching {
      checkCancelled()
      ZipFileCompat(File(path)).use { base ->
        scan(base, patterns.toList())
        if (found.containsAll(patterns)) return@use
        info.visitEvidenceSplits(base, info.evidenceSplits(this is Installed), checkCancelled, onIncomplete) { _, split ->
          val remaining = patterns.filterNot(found::contains)
          scan(split, remaining)
        }
      }
    }.getOrElseRecoverable { onIncomplete() }
    return found
  }
}
