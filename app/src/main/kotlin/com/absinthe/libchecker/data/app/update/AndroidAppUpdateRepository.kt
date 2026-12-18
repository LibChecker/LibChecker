package com.absinthe.libchecker.data.app.update

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import com.absinthe.libchecker.BuildConfig
import com.absinthe.libchecker.api.ApiManager
import com.absinthe.libchecker.api.bean.GetAppUpdateInfo
import com.absinthe.libchecker.api.request.GetAppUpdateRequest
import com.absinthe.libchecker.domain.app.update.AppSelfUpdatePolicy
import com.absinthe.libchecker.domain.app.update.AppUpdateChannel
import com.absinthe.libchecker.domain.app.update.AppUpdateInstallResult
import com.absinthe.libchecker.domain.app.update.AppUpdateRepository
import com.absinthe.libchecker.domain.settings.repository.GitHubCredentialsRepository
import com.absinthe.libchecker.utils.OsUtils
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonEncodingException
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import retrofit2.HttpException

class AndroidAppUpdateRepository(
  private val context: Context,
  private val credentials: GitHubCredentialsRepository,
  packageInstaller: PackageInstaller? = null,
  request: GetAppUpdateRequest? = null,
  okHttpClient: OkHttpClient? = null,
  private val sdkInt: Int = Build.VERSION.SDK_INT
) : AppUpdateRepository {
  private val packageInstaller by lazy { packageInstaller ?: context.packageManager.packageInstaller }
  private val request by lazy { request ?: ApiManager.create<GetAppUpdateRequest>() }
  private val okHttpClient by lazy { okHttpClient ?: ApiManager.okHttpClient }

  override suspend fun requestUpdateInfo(channel: AppUpdateChannel): GetAppUpdateInfo? {
    val requestValue = channel.requestValue
    val authorization = credentials.authorizationHeaderFor(ApiManager.ASSETS_REPO_BASE_URL)
    return runCatching {
      request.requestAppUpdateInfo(requestValue, authorization)
    }.getOrElse { e ->
      if (e is CancellationException) throw e
      if (!e.isUpdateRequestFailure()) throw e
      runCatching {
        request.requestDirectAppUpdateInfo(requestValue)
      }.getOrElse { directError ->
        if (directError is CancellationException) throw directError
        if (!directError.isUpdateRequestFailure()) throw directError
        request.requestFallbackAppUpdateInfo(requestValue)
      }
    }
  }

  private fun Throwable.isUpdateRequestFailure(): Boolean = this is IOException || this is HttpException || this is JsonDataException || this is JsonEncodingException

  override suspend fun installUpdate(url: String): AppUpdateInstallResult = withContext(Dispatchers.IO) {
    if (!AppSelfUpdatePolicy.isSelfUpdateEnabled(BuildConfig.IS_DEV_VERSION)) {
      return@withContext AppUpdateInstallResult.Unsupported
    }

    val installWithoutUserAction = AppSelfUpdatePolicy.supportsUserActionNotRequiredInstall(sdkInt)
    if (installWithoutUserAction && !hasUserActionNotRequiredInstallPermission()) {
      return@withContext AppUpdateInstallResult.Unsupported
    }

    runCatching {
      okHttpClient.newCall(url.toApkRequest()).execute().use { response ->
        if (!response.isSuccessful) {
          return@withContext AppUpdateInstallResult.Failure("HTTP ${response.code}")
        }

        val body = response.body
        val contentLength = body.contentLength()
        if (installWithoutUserAction) {
          installWithPackageInstaller(body, contentLength)
        } else {
          installWithSystemInstaller(body)
        }
      }
    }.getOrElse { throwable ->
      if (throwable is CancellationException) {
        throw throwable
      }
      AppUpdateInstallResult.Failure(throwable.message ?: throwable::class.java.simpleName)
    }
  }

  private fun installWithPackageInstaller(body: ResponseBody, sizeBytes: Long): AppUpdateInstallResult {
    val sessionId = createSelfUpdateSession(sizeBytes)
    val session = packageInstaller.openSession(sessionId)
    val previousVersionInfo = context.getAppUpdateNotificationVersionInfo()
    try {
      runCatching {
        body.byteStream().use { input ->
          session.openWrite(APK_SESSION_NAME, 0, sizeBytes).use { output ->
            input.copyTo(output)
            session.fsync(output)
          }
        }
        session.commit(createStatusIntentSender(sessionId, previousVersionInfo))
        return AppUpdateInstallResult.Started
      }.getOrElse { throwable ->
        runCatching { session.abandon() }
        throw throwable
      }
    } finally {
      session.close()
    }
  }

  @Suppress("DEPRECATION")
  private fun installWithSystemInstaller(body: ResponseBody): AppUpdateInstallResult {
    val targetDir = File(context.cacheDir, UPDATE_CACHE_DIR_NAME)
    if (!targetDir.exists() && !targetDir.mkdirs()) {
      return AppUpdateInstallResult.Failure("Failed to create ${targetDir.absolutePath}")
    }

    val targetFile = File(targetDir, APK_SESSION_NAME)
    val tempFile = File(targetDir, "$APK_SESSION_NAME.tmp")
    if (tempFile.exists()) {
      tempFile.delete()
    }
    body.byteStream().use { input ->
      tempFile.outputStream().use { output ->
        input.copyTo(output)
      }
    }
    if (targetFile.exists()) {
      targetFile.delete()
    }
    if (!tempFile.renameTo(targetFile)) {
      tempFile.copyTo(targetFile, overwrite = true)
      tempFile.delete()
    }

    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", targetFile)
    val intent = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
      setDataAndType(uri, MIMETYPE_APK)
      putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching {
      context.startActivity(intent)
    }.getOrElse { e ->
      if (e !is ActivityNotFoundException) throw e
      return AppUpdateInstallResult.Failure(e.message ?: e::class.java.simpleName)
    }
    return AppUpdateInstallResult.Started
  }

  private fun hasUserActionNotRequiredInstallPermission(): Boolean {
    return context.checkSelfPermission(UPDATE_PACKAGES_WITHOUT_USER_ACTION) == PackageManager.PERMISSION_GRANTED
  }

  private fun createSelfUpdateSession(sizeBytes: Long): Int {
    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
      setAppPackageName(context.packageName)
      if (sizeBytes > 0) {
        setSize(sizeBytes)
      }
      if (OsUtils.atLeastS()) {
        setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
      }
    }
    return packageInstaller.createSession(params)
  }

  private fun createStatusIntentSender(
    sessionId: Int,
    previousVersionInfo: AppUpdateNotificationVersionInfo?
  ) = PendingIntent.getBroadcast(
    context,
    sessionId,
    Intent(context, AppUpdateInstallResultReceiver::class.java)
      .setPackage(context.packageName)
      .putExtra(AppUpdateInstallResultReceiver.EXTRA_SESSION_ID, sessionId)
      .apply {
        previousVersionInfo?.let {
          putExtra(AppUpdateInstallResultReceiver.EXTRA_PREVIOUS_VERSION_NAME, it.versionName)
          putExtra(AppUpdateInstallResultReceiver.EXTRA_PREVIOUS_VERSION_CODE, it.versionCode)
        }
      },
    PendingIntent.FLAG_UPDATE_CURRENT or mutablePendingIntentFlag()
  ).intentSender

  private fun mutablePendingIntentFlag(): Int {
    return if (OsUtils.atLeastS()) {
      PendingIntent.FLAG_MUTABLE
    } else {
      0
    }
  }

  private fun String.toApkRequest(): Request {
    return Request.Builder()
      .url(this)
      .header("Referer", context.packageName)
      .build()
  }

  private val AppUpdateChannel.requestValue: String
    get() = when (this) {
      AppUpdateChannel.STABLE -> "stable"
      AppUpdateChannel.CI -> "ci"
    }

  private companion object {
    const val APK_SESSION_NAME = "base.apk"
    const val MIMETYPE_APK = "application/vnd.android.package-archive"
    const val UPDATE_CACHE_DIR_NAME = "app_update"
    const val UPDATE_PACKAGES_WITHOUT_USER_ACTION = "android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION"
  }
}
