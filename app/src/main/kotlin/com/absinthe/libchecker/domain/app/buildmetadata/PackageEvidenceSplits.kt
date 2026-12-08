package com.absinthe.libchecker.domain.app.buildmetadata

import android.content.pm.PackageInfo
import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.apk.isMatchingApkSet
import com.absinthe.libchecker.utils.apk.readApkIdentity
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import java.io.File

// Imported archives own only their declared members. Frozen installed apps may
// need recovery from the installation directory when PackageManager omits splits.
internal fun PackageInfo.evidenceSplits(installed: Boolean): List<File> {
  val app = applicationInfo ?: return emptyList()
  val base = app.sourceDir ?: return emptyList()
  val paths = app.splitSourceDirs.orEmpty().toMutableSet()
  if (installed) paths.addAll(PackageUtils.getSplitsSourceDir(this).orEmpty())
  return paths.filter { it != base }.sorted().map(::File)
}

// Borrow the base handle and keep at most one additional archive open.
// A malformed member must not erase evidence from its readable siblings.
internal fun PackageInfo.visitEvidenceSplits(
  base: IZipFile,
  splits: List<File>,
  checkCancelled: () -> Unit,
  onReadFailure: () -> Unit,
  visit: (File, IZipFile) -> Unit
) {
  if (splits.isEmpty()) return
  val identity = runCatching {
    checkCancelled()
    base.readApkIdentity()
  }.getOrElseRecoverable { e ->
    onReadFailure()
    return
  }
  val seen = mutableSetOf<String>()
  for (apk in splits) {
    checkCancelled()
    runCatching {
      ZipFileCompat(apk).use { zip ->
        val split = zip.readApkIdentity()
        if (listOf(identity, split).isMatchingApkSet(packageName) && seen.add(split.getValue("split"))) {
          visit(apk, zip)
        } else {
          onReadFailure()
        }
      }
    }.getOrElseRecoverable { e ->
      onReadFailure()
    }
  }
  checkCancelled()
}
