package com.absinthe.libchecker.domain.app.packageinfo

import android.content.ContentResolver
import android.net.Uri
import com.absinthe.libchecker.utils.apk.ApkArchiveCache
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import java.io.Closeable
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okio.buffer
import okio.sink
import okio.source
import timber.log.Timber

class PrepareApkAnalysisPackageUseCase(
  private val contentResolver: ContentResolver,
  private val getArchivePackageInfo: GetArchivePackageInfoUseCase
) {

  suspend operator fun invoke(cacheDir: File, uri: Uri, retained: Result.Available? = null): Result {
    var targetFile: File? = null
    var delivered = false
    try {
      runCatching {
        val result = withContext(Dispatchers.IO) {
          currentCoroutineContext().ensureActive()
          if (retained != null && retained.file.isFile) {
            val app = retained.packageInfo.applicationInfo
            if (app?.sourceDir?.let { File(it).isFile } == true && app.splitSourceDirs.orEmpty().all { File(it).isFile }) {
              return@withContext retained
            }
            // The extracted base or splits can be evicted independently of the retained archive.
            return@withContext readPackage(retained.file)
          }
          val file = ApkArchiveCache.createImport(cacheDir)
          targetFile = file
          val input = contentResolver.openInputStream(uri) ?: return@withContext Result.Unreadable
          input.use {
            val fileSize = it.available()
            val freeSize = cacheDir.usableSpace
            if (freeSize <= fileSize * 1.5) {
              return@withContext Result.NotEnoughStorage
            }
            file.sink().buffer().use { sink ->
              sink.writeAll(it.source())
            }
          }
          currentCoroutineContext().ensureActive()
          readPackage(file)
        }
        delivered = result.file != null
        return result
      }.getOrElseRecoverable { e ->
        Timber.w(e, "Unable to prepare APK for analysis")
        return Result.Unreadable
      }
    } finally {
      // This also handles cancellation when withContext cannot deliver its result.
      if (!delivered) {
        targetFile?.let { file ->
          withContext(NonCancellable + Dispatchers.IO) { file.deleteApkAnalysisCache() }
        }
      }
    }
  }

  private suspend fun readPackage(file: File): Result {
    val archive = getArchivePackageInfo.read(file, currentCoroutineContext()::ensureActive)
    return if (archive == null) Result.InvalidPackage(file) else Result.Available(file, archive)
  }

  sealed interface Result {
    val file: File?
      get() = null

    data class Available(override val file: File, val archive: ArchivePackage) : Result {
      val packageInfo get() = archive.packageInfo
    }
    data class InvalidPackage(override val file: File) : Result
    data object Unreadable : Result
    data object NotEnoughStorage : Result
  }
}

internal fun File.retainApkAnalysisCache(): Closeable = ApkArchiveCache.retain(this)

internal fun File.releaseApkAnalysisCache() = ApkArchiveCache.releaseOwner(this)

internal fun File.deleteApkAnalysisCache() = ApkArchiveCache.releaseOwner(this, synchronous = true)
