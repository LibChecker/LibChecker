package com.absinthe.libchecker.utils.apk

import android.content.pm.PackageInfo
import com.absinthe.libchecker.LibCheckerApp
import com.absinthe.libchecker.compat.PackageManagerCompat
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.utils.extensions.requireAvailableCacheDir
import com.absinthe.libchecker.utils.fromJson
import java.io.File
import okio.buffer
import okio.source
import timber.log.Timber

class XAPKParser(private val file: File, private val flags: Int = 0) {

  constructor(filePath: String) : this(File(filePath))

  fun getPackageInfo(): PackageInfo? {
    return runCatching { parse() }.onFailure {
      Timber.w(it, "Failed to parse XAPK file")
    }.getOrNull()
  }

  private fun parse(): PackageInfo {
    ApkArchiveStager.open(file).use { zipFile ->
      val entry =
        zipFile.getEntry("manifest.json") ?: throw Exception("Failed to get manifest.json entry")
      val manifestIS = zipFile.getInputStream(entry)
      manifestIS.source().buffer().use {
        val json =
          it.readUtf8().fromJson<XAPKManifest>() ?: throw Exception("Failed to parse manifest.json")
        val apkFiles = dumpApks(zipFile, json)
        val baseApkFile = apkFiles.firstOrNull { it.name == json.package_name + ".apk" }
          ?: throw Exception("Failed to get base APK entry")
        return PackageManagerCompat.getPackageArchiveInfo(baseApkFile.path, flags)
          ?.also { pai ->
            pai.applicationInfo?.let { ai ->
              ai.sourceDir = baseApkFile.path
              ai.publicSourceDir = baseApkFile.path
              ai.splitSourceDirs = apkFiles
                .filter { file -> file != baseApkFile }
                .map { file -> file.path }
                .toTypedArray()
              ai.splitPublicSourceDirs = ai.splitSourceDirs
            }
          } ?: throw Exception("Failed to get PackageArchiveInfo")
      }
    }
  }

  private fun dumpApks(zipFile: ZipFileCompat, json: XAPKManifest): List<File> {
    Timber.d("Dumping apks")
    val entries = json.split_apks.map { apkConfig ->
      val entry =
        zipFile.getEntry(apkConfig.file) ?: throw Exception("Failed to get split entry")
      entry to apkConfig.file.replace("config.", "split_config.")
    }
    val cacheRoot = File(LibCheckerApp.app.requireAvailableCacheDir(), "xapk")
    return ApkArchiveStager.stage(file, cacheRoot, zipFile, entries, requiredBase = json.package_name + ".apk")
  }
}
