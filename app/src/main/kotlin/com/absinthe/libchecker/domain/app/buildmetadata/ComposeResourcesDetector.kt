package com.absinthe.libchecker.domain.app.buildmetadata

import android.content.pm.PackageInfo
import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.utils.apk.isMatchingApkSet
import com.absinthe.libchecker.utils.apk.readApkIdentity
import com.absinthe.libchecker.utils.dex.DexArchiveScanner
import com.absinthe.libchecker.utils.extensions.toClassDefType
import java.io.File
import java.util.concurrent.CancellationException

object ComposeResourcesDetector {
  private const val COMPOSE_RESOURCES_ASSET_PREFIX = "assets/composeResources/"

  private const val COMPOSE_RESOURCES_PROVIDER = "org.jetbrains.compose.resources.AndroidContextProvider"

  private val COMPOSE_RESOURCES_CLASS_PATTERN = "org.jetbrains.compose.resources.*".toClassDefType()

  private val COMPOSE_RESOURCES_CLASS_PATTERNS = listOf(COMPOSE_RESOURCES_CLASS_PATTERN)

  fun PackageInfo.usesComposeMultiplatformResources(
    openedBaseZip: IZipFile? = null,
    checkCancelled: () -> Unit = {}
  ): Boolean {
    checkCancelled()
    val sourceDir = applicationInfo?.sourceDir ?: return false
    return try {
      val splits = evidenceSplits(installed = true)
      fun detect(base: IZipFile): Boolean {
        return hasComposeMultiplatformResources({ base.anyMember(splits, checkCancelled, it) }, checkCancelled) {
          buildList {
            add(base.readApkIdentity())
            for (file in splits) {
              checkCancelled()
              add(ZipFileCompat(file).use { it.readApkIdentity() })
            }
          }.isMatchingApkSet(packageName)
        }
      }
      if (openedBaseZip != null) detect(openedBaseZip) else ZipFileCompat(File(sourceDir)).use(::detect)
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      false
    }
  }

  internal fun IZipFile.hasComposePayload(checkCancelled: () -> Unit): Boolean = getZipEntries().asSequence().any { entry ->
    checkCancelled()
    !entry.isDirectory && entry.name.startsWith(COMPOSE_RESOURCES_ASSET_PREFIX)
  }

  internal fun PackageInfo.hasComposeMultiplatformResources(
    anyApk: ((IZipFile) -> Boolean) -> Boolean,
    checkCancelled: () -> Unit = {},
    matchesPackage: () -> Boolean
  ): Boolean {
    if (!anyApk { it.hasComposePayload(checkCancelled) } || !matchesPackage()) return false
    return hasRuntime(anyApk, checkCancelled)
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

  private fun PackageInfo.hasRuntime(anyApk: ((IZipFile) -> Boolean) -> Boolean, checkCancelled: () -> Unit): Boolean {
    val hasResourcesProvider = providers?.any { it.name == COMPOSE_RESOURCES_PROVIDER } == true
    return hasResourcesProvider || anyApk { zip ->
      DexArchiveScanner.findDexClasses(zip, COMPOSE_RESOURCES_CLASS_PATTERNS, checkCancelled = checkCancelled)
        .contains(COMPOSE_RESOURCES_CLASS_PATTERN)
    }
  }
}
