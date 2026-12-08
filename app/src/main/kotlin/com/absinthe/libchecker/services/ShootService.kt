package com.absinthe.libchecker.services

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.absinthe.libchecker.R
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.home.ui.MainActivity
import com.absinthe.libchecker.domain.snapshot.display.FormatSnapshotTimestampUseCase
import com.absinthe.libchecker.domain.snapshot.list.capture.CaptureInstalledSnapshotUseCase
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libraries.utils.manager.TimeRecorder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.android.ext.android.inject
import timber.log.Timber

private const val SHOOT_CHANNEL_ID = "shoot_channel"

const val ACTION_SHOOT_AND_STOP_AUTO = "action_shoot_and_stop_auto"
const val EXTRA_DROP_PREVIOUS = "extra_drop_previous"

class ShootService : LifecycleService() {

  private val notificationIdShoot = Process.myPid()
  private val notificationIdShootSuccess = notificationIdShoot + 1
  private val builder by lazy { NotificationCompat.Builder(this, SHOOT_CHANNEL_ID) }
  private val notificationManager by lazy { getSystemService(NotificationManager::class.java) }
  private val installedAppRepository: InstalledAppRepository by inject()
  private val captureInstalledSnapshot: CaptureInstalledSnapshotUseCase by inject()
  private val formatSnapshotTimestamp: FormatSnapshotTimestampUseCase by inject()
  private var requestId: String? = null
  private var captureStartId = 0
  private var latestStartId = 0
  private var captureJob: Job? = null
  private var areNotificationsEnabled = false

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    super.onStartCommand(intent, flags, startId)
    latestStartId = startId
    val id = intent?.getStringExtra(EXTRA_REQUEST_ID)
    if (id == null || intent.action != ACTION_SHOOT_AND_STOP_AUTO || !coordinator.start(id)) {
      if (requestId == null) stopSelfResult(startId)
      return START_NOT_STICKY
    }
    captureStartId = startId
    requestId = id
    val dropPrevious = intent.getBooleanExtra(EXTRA_DROP_PREVIOUS, false)
    captureJob = lifecycleScope.launch {
      var timestamp: Long? = null
      try {
        if (!showNotification()) return@launch
        notificationManager.cancel(notificationIdShootSuccess)
        areNotificationsEnabled = notificationManager.areNotificationsEnabled() && (
          !OsUtils.atLeastT() ||
            ContextCompat.checkSelfPermission(this@ShootService, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
          )
        timestamp = withContext(Dispatchers.IO) {
          computeSnapshotsImpl(id, installedAppRepository.getApplicationList(true), dropPrevious)
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Timber.w(e, "Snapshot capture failed")
      } finally {
        if (requestId == id) {
          try {
            finishShooting(timestamp)
          } catch (e: RuntimeException) {
            Timber.w(e, "Failed to update capture notification")
          } finally {
            requestId = null
            coordinator.finish(id, timestamp)
            stopSelfResult(latestStartId)
          }
        }
      }
    }
    return START_NOT_STICKY
  }

  private fun cancelCapture() {
    captureJob?.cancel()
    requestId?.let { coordinator.finish(it, null) }
    requestId = null
    stopForeground(STOP_FOREGROUND_REMOVE)
  }

  override fun onDestroy() {
    cancelCapture()
    super.onDestroy()
  }

  override fun onTimeout(startId: Int) {
    if (startId < captureStartId || requestId == null) return
    cancelCapture()
    stopSelfResult(latestStartId)
  }

  override fun onTimeout(startId: Int, fgsType: Int) = onTimeout(startId)

  private fun showNotification(): Boolean {
    initBuilder()

    return runCatching {
      val name = getString(R.string.channel_shoot)
      val importance = NotificationManager.IMPORTANCE_DEFAULT
      val channel = NotificationChannel(SHOOT_CHANNEL_ID, name, importance)
      notificationManager.createNotificationChannel(channel)
      if (OsUtils.atLeastU()) {
        startForeground(
          notificationIdShoot,
          builder.build(),
          ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
        )
      } else {
        startForeground(notificationIdShoot, builder.build())
      }
    }.onFailure {
      Timber.w(it, "Failed to start snapshot foreground service")
    }.isSuccess
  }

  private suspend fun computeSnapshotsImpl(id: String, appList: List<PackageInfo>, dropPrevious: Boolean): Long {
    val timer = TimeRecorder().also {
      it.start()
    }
    if (areNotificationsEnabled) {
      builder.setProgress(appList.size, 0, false)
      notificationManager.notify(notificationIdShoot, builder.build())
    }

    val result = captureInstalledSnapshot(
      CaptureInstalledSnapshotUseCase.Request(
        appList = appList,
        dropPrevious = dropPrevious,
        systemProps = mapOf(
          Constants.SystemProps.RO_BUILD_VERSION_SECURITY_PATCH to Build.VERSION.SECURITY_PATCH,
          Constants.SystemProps.RO_BUILD_ID to Build.ID
        )
      )
    ) { progress ->
      coordinator.progress(id, progress.percent)
      if (areNotificationsEnabled) {
        builder.setProgress(progress.total, progress.count, false)
        notificationManager.notify(notificationIdShoot, builder.build())
      }
    }
    timer.end()
    Timber.d("computeSnapshots: $timer")
    return result.timestamp
  }

  private fun finishShooting(timestamp: Long?) {
    stopForeground(STOP_FOREGROUND_REMOVE)
    notificationManager.cancel(notificationIdShoot)
    if (areNotificationsEnabled) {
      val title = if (timestamp == null) R.string.package_list_load_failed else R.string.noti_shoot_title_saved
      builder.setProgress(0, 0, false)
        .setOngoing(false)
        .setContentTitle(getString(title))
        .setContentText(timestamp?.let(formatSnapshotTimestamp::invoke))
      notificationManager.notify(notificationIdShootSuccess, builder.build())
    }
  }

  private fun initBuilder() {
    val pi = PendingIntent.getActivity(
      this,
      0,
      Intent(this, MainActivity::class.java).also {
        it.action = Constants.ACTION_SNAPSHOT
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      },
      PendingIntent.FLAG_IMMUTABLE
    )
    builder.setContentTitle(getString(R.string.noti_shoot_title))
      .setSmallIcon(R.drawable.ic_logo)
      .setLargeIcon(this.getDrawable(R.mipmap.ic_launcher)?.toBitmap())
      .setContentIntent(pi)
      .setProgress(0, 0, true)
      .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
      .setSilent(true)
      .setOngoing(true)
      .setAutoCancel(false).apply {
        if (!OsUtils.atLeastS()) {
          color = getNotificationColor()
        }
      }
  }

  private fun getNotificationColor(): Int {
    return runCatching {
      getColorByAttr(androidx.appcompat.R.attr.colorPrimary)
    }.getOrElse {
      Timber.w(it, "Failed to resolve notification color")
      this.getColor(R.color.md_theme_libchecker_light_primary)
    }
  }

  companion object {
    private const val EXTRA_REQUEST_ID = "request_id"
    internal val coordinator = SnapshotCaptureCoordinator.process

    internal fun request(context: Context, dropPrevious: Boolean): String? {
      val id = coordinator.reserve() ?: return null
      try {
        context.startForegroundService(
          Intent(context, ShootService::class.java).apply {
            action = ACTION_SHOOT_AND_STOP_AUTO
            putExtra(EXTRA_REQUEST_ID, id)
            putExtra(EXTRA_DROP_PREVIOUS, dropPrevious)
          }
        ) ?: coordinator.finish(id, null)
        Handler(Looper.getMainLooper()).postDelayed({ coordinator.expireLaunch(id) }, 30000L)
      } catch (e: RuntimeException) {
        Timber.w(e, "Failed to launch snapshot capture")
        coordinator.finish(id, null)
      }
      return id
    }
  }
}
