package com.absinthe.libchecker.domain.app.buildmetadata

import android.content.pm.PackageInfo
import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.utils.apk.isMatchingApkSet
import com.absinthe.libchecker.utils.apk.readApkIdentity
import com.absinthe.libchecker.utils.dex.DexArchiveScanner
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.extensions.toClassDefType
import java.io.File

object ComposeResourcesDetector {
  internal const val COMPOSE_RESOURCES_ASSET_PREFIX = "assets/composeResources/"

  private const val COMPOSE_RESOURCES_PROVIDER = "org.jetbrains.compose.resources.AndroidContextProvider"

  private val COMPOSE_RESOURCES_CLASS_PATTERN = "org.jetbrains.compose.resources.*".toClassDefType()

  private val COMPOSE_RESOURCES_CLASS_PATTERNS = listOf(COMPOSE_RESOURCES_CLASS_PATTERN)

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

  internal fun IZipFile.hasComposePayload(checkCancelled: () -> Unit): Boolean = getZipEntries().asSequence().any { entry ->
    checkCancelled()
    !entry.isDirectory && entry.name.startsWith(COMPOSE_RESOURCES_ASSET_PREFIX)
  }

  internal fun PackageInfo.hasComposeMultiplatformResources(
    anyApk: ((IZipFile) -> Boolean) -> Boolean,
    checkCancelled: () -> Unit = {},
    onFailure: ((Exception) -> Unit)? = null,
    matchesPackage: () -> Boolean
  ): Boolean {
    if (!anyApk { it.hasComposePayload(checkCancelled) } || !matchesPackage()) return false
    return hasRuntime(anyApk, checkCancelled, onFailure)
  }

  // The detail scan has already checked the payload and validated every split
  // against the base. A standalone archive still needs its own identity check.
  internal fun PackageInfo.confirmComposeResources(base: IZipFile, splits: List<File>, checkCancelled: () -> Unit): Boolean {
    if (splits.isEmpty() && !listOf(base.readApkIdentity()).isMatchingApkSet(packageName)) return false
    return hasRuntime({ base.anyMember(splits, checkCancelled, it) }, checkCancelled)
  }

  private fun IZipFile.anyMember(splits: List<File>, checkCancelled: () -> Unit, test: (IZipFile) -> Boolean): Boolean = test(this) || splits.any { file ->
    checkCancelled()
    ZipFileCompat(file).use(test)
  }

  private fun PackageInfo.hasRuntime(anyApk: ((IZipFile) -> Boolean) -> Boolean, checkCancelled: () -> Unit, onFailure: ((Exception) -> Unit)? = null): Boolean {
    val hasResourcesProvider = providers?.any { it.name == COMPOSE_RESOURCES_PROVIDER } == true
    return hasResourcesProvider || anyApk { zip ->
      DexArchiveScanner.scanDexClasses(zip, COMPOSE_RESOURCES_CLASS_PATTERNS, hasAny = false, checkCancelled = checkCancelled, onFailure = onFailure)
        .contains(COMPOSE_RESOURCES_CLASS_PATTERN)
    }
  }
}
