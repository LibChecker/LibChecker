package com.absinthe.libchecker.domain.app.buildmetadata

import android.content.pm.PackageInfo
import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.PackageUtils.getSplitsSourceDir
import com.absinthe.libchecker.utils.apk.isMatchingApkSet
import com.absinthe.libchecker.utils.apk.readApkIdentity
import com.absinthe.libchecker.utils.dex.DexArchiveScanner
import com.absinthe.libchecker.utils.dex.DexArchiveScanner.findDexClasses
import com.absinthe.libchecker.utils.extensions.toClassDefType
import java.io.File
import java.util.concurrent.CancellationException

object ComposeResourcesDetector {
  private const val COMPOSE_RESOURCES_ASSET_PREFIX = "assets/composeResources/"

  private const val COMPOSE_RESOURCES_PROVIDER = "org.jetbrains.compose.resources.AndroidContextProvider"

  private val COMPOSE_RESOURCES_CLASS_PATTERN = "org.jetbrains.compose.resources.*".toClassDefType()

  private val COMPOSE_RESOURCES_CLASS_PATTERNS = listOf(COMPOSE_RESOURCES_CLASS_PATTERN)

  fun PackageInfo.usesComposeMultiplatformResources(openedBaseZip: IZipFile? = null, checkCancelled: () -> Unit = {}): Boolean {
    checkCancelled()
    val sourceDir = applicationInfo?.sourceDir ?: return false
    val openedSplits = mutableListOf<IZipFile>()
    return try {
      val apkFiles = buildList {
        add(File(sourceDir))
        applicationInfo?.splitSourceDirs?.forEach { add(File(it)) }
        PackageUtils.getSplitsSourceDir(this@usesComposeMultiplatformResources)?.forEach { add(File(it)) }
      }.distinct()
      if (apkFiles.any { !it.isFile || !it.canRead() }) return false

      val apkZips = apkFiles.map { apkFile ->
        checkCancelled()
        if (apkFile.path == sourceDir && openedBaseZip != null) {
          openedBaseZip
        } else {
          ZipFileCompat(apkFile).also(openedSplits::add)
        }
      }
      hasComposeMultiplatformResources(apkZips, checkCancelled) {
        apkZips.map {
          checkCancelled()
          it.readApkIdentity()
        }.isMatchingApkSet(packageName)
      }
    } catch (e: Throwable) {
      if (e is CancellationException) throw e
      false
    } finally {
      openedSplits.forEach(IZipFile::close)
    }
  }

  internal fun PackageInfo.hasComposeMultiplatformResources(apkZips: List<IZipFile>, checkCancelled: () -> Unit = {}, matchesPackage: () -> Boolean): Boolean {
    val hasResourcesPayload = apkZips.any { zip ->
      zip.getZipEntries().asSequence().any { entry ->
        checkCancelled()
        !entry.isDirectory && entry.name.startsWith(COMPOSE_RESOURCES_ASSET_PREFIX)
      }
    }
    // Reject missing assets before parsing every binary manifest, but validate ownership before scanning DEX.
    if (!hasResourcesPayload || !matchesPackage()) return false

    val hasResourcesProvider = providers?.any { it.name == COMPOSE_RESOURCES_PROVIDER } == true
    return hasResourcesProvider || apkZips.any { zip ->
      DexArchiveScanner.findDexClasses(zip, COMPOSE_RESOURCES_CLASS_PATTERNS, checkCancelled = checkCancelled)
        .contains(COMPOSE_RESOURCES_CLASS_PATTERN)
    }
  }
}
