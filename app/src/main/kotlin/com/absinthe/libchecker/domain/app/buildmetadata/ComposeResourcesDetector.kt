package com.absinthe.libchecker.domain.app.buildmetadata

import android.content.pm.PackageInfo
import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.utils.apk.isMatchingApkSet
import com.absinthe.libchecker.utils.apk.readApkIdentity
import com.absinthe.libchecker.utils.dex.DexArchiveScanner
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import java.io.File

object ComposeResourcesDetector {
  fun PackageInfo.usesComposeMultiplatformResources(
    openedBaseZip: IZipFile? = null,
    checkCancelled: () -> Unit = {}
  ): Boolean = probeComposeResources(openedBaseZip, checkCancelled) == true

  internal fun PackageInfo.probeComposeResources(
    openedBaseZip: IZipFile?,
    checkCancelled: () -> Unit
  ): Boolean? {
    checkCancelled()
    val sourceDir = applicationInfo?.sourceDir ?: return null
    return runCatching {
      val splits = evidenceSplits(installed = true)
      fun detect(base: IZipFile): Boolean? {
        var incomplete = false
        val found = hasComposeMultiplatformResources({ base.anyMember(splits, checkCancelled, it) }, checkCancelled, { incomplete = true }) {
          buildList {
            add(base.readApkIdentity())
            for (file in splits) {
              checkCancelled()
              add(ZipFileCompat(file).use { it.readApkIdentity() })
            }
          }.isMatchingApkSet(packageName).also { if (!it) incomplete = true }
        }
        return found.takeIf { it || !incomplete }
      }
      if (openedBaseZip != null) detect(openedBaseZip) else ZipFileCompat(File(sourceDir)).use(::detect)
    }.getOrElseRecoverable { e ->
      null
    }
  }

  internal fun PackageInfo.hasComposeMultiplatformResources(
    anyApk: ((IZipFile) -> Boolean) -> Boolean,
    checkCancelled: () -> Unit = {},
    onFailure: ((Exception) -> Unit)? = null,
    matchesPackage: () -> Boolean
  ): Boolean {
    val payload = anyApk { ComposeResourceEvidence.hasPayload(ZipBuildInput(it), checkCancelled) }
    return confirmRuntime(payload, matchesPackage, anyApk, checkCancelled, onFailure)
  }

  // Detail already found the payload and validated its splits. A standalone
  // archive still needs its own identity check.
  internal fun PackageInfo.confirmComposeResources(base: IZipFile, splits: List<File>, checkCancelled: () -> Unit): Boolean {
    return confirmRuntime(
      true,
      { splits.isNotEmpty() || listOf(base.readApkIdentity()).isMatchingApkSet(packageName) },
      { base.anyMember(splits, checkCancelled, it) },
      checkCancelled,
      null
    )
  }

  private fun IZipFile.anyMember(splits: List<File>, checkCancelled: () -> Unit, test: (IZipFile) -> Boolean): Boolean = test(this) || splits.any { file ->
    checkCancelled()
    ZipFileCompat(file).use(test)
  }

  private fun PackageInfo.confirmRuntime(
    payload: Boolean,
    matchesPackage: () -> Boolean,
    anyApk: ((IZipFile) -> Boolean) -> Boolean,
    checkCancelled: () -> Unit,
    onFailure: ((Exception) -> Unit)?
  ): Boolean = ComposeResourceEvidence.matches(
    payload,
    matchesPackage,
    { providers?.any { it.name == ComposeResourceEvidence.PROVIDER } == true }
  ) {
    anyApk { zip ->
      DexArchiveScanner.scanDexClasses(zip, ComposeResourceEvidence.classPatterns, hasAny = false, checkCancelled = checkCancelled, onFailure = onFailure).isNotEmpty()
    }
  }
}
