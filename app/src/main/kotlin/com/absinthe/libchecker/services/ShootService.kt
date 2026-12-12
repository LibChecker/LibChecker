package com.absinthe.libchecker.services

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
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
import com.absinthe.libchecker.domain.snapshot.display.FormatSnapshotTimestampUseCase
import com.absinthe.libchecker.domain.snapshot.list.capture.CaptureInstalledSnapshotUseCase
import com.absinthe.libchecker.domain.snapshot.list.capture.SnapshotHistoryProtected
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotHistoryProtection
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDropTarget
import com.absinthe.libchecker.ui.home.homeNotificationIntent
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libraries.utils.manager.TimeRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.android.ext.android.inject
import timber.log.Timber

private const val SHOOT_CHANNEL_ID = "shoot_channel"

private const val ACTION_SHOOT_AND_STOP_AUTO = "action_shoot_and_stop_auto"
private const val EXTRA_PREVIOUS_TIMESTAMP = "previous_timestamp"
private const val EXTRA_PREVIOUS_REVISION = "previous_revision"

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
    areNotificationsEnabled = false
    val dropPrevious = intent.getStringExtra(EXTRA_PREVIOUS_REVISION)?.let { revision ->
      SnapshotDropTarget(intent.getLongExtra(EXTRA_PREVIOUS_TIMESTAMP, 0L), revision)
    }
    captureJob = lifecycleScope.launch {
      var timestamp: Long? = null
      var protection: SnapshotHistoryProtection? = null
      try {
        runCatching {
          if (!showNotification()) return@launch
          notificationManager.cancel(notificationIdShootSuccess)
          areNotificationsEnabled = notificationManager.areNotificationsEnabled() && (
            !OsUtils.atLeastT() ||
              ContextCompat.checkSelfPermission(this@ShootService, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            )
          withContext(Dispatchers.IO) {
            computeSnapshotsImpl(id, installedAppRepository.getApplicationList(true), dropPrevious) { timestamp = it }
          }
        }.getOrElseRecoverable { e ->
          if (e is SnapshotHistoryProtected) protection = e.reason
          Timber.w(e, "Snapshot capture failed")
        }
      } finally {
        try {
          runCatching {
            if (requestId == id) finishShooting(timestamp, protection)
          }.getOrElse { e ->
            if (e !is RuntimeException) throw e
            Timber.w(e, "Failed to update capture notification")
          }
        } finally {
          coordinator.finish(id, timestamp, protection)
          if (requestId == id) {
            requestId = null
            stopSelfResult(latestStartId)
          }
        }
      }
    }
    return START_NOT_STICKY
  }

  private fun cancelCapture() {
    captureJob?.cancel()
    // Stop foreground work immediately. The capture coroutine resolves the transaction outcome.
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

  private suspend fun computeSnapshotsImpl(
    id: String,
    appList: List<PackageInfo>,
    dropPrevious: SnapshotDropTarget?,
    onCommitted: (Long) -> Unit
  ) {
    val timer = TimeRecorder().also {
      it.start()
    }
    captureInstalledSnapshot(
      CaptureInstalledSnapshotUseCase.Request(
        appList = appList,
        dropPrevious = dropPrevious,
        systemProps = mapOf(
          Constants.SystemProps.RO_BUILD_VERSION_SECURITY_PATCH to Build.VERSION.SECURITY_PATCH,
          Constants.SystemProps.RO_BUILD_ID to Build.ID
        )
      ),
      onCommitted = onCommitted
    ) { progress ->
      withContext(Dispatchers.Main.immediate) {
        if (requestId != id) return@withContext
        coordinator.progress(id, progress.percent)
        if (areNotificationsEnabled) {
          runCatching {
            builder.setProgress(progress.total, progress.count, false)
            notificationManager.notify(notificationIdShoot, builder.build())
          }.getOrElse { e ->
            if (e !is RuntimeException) throw e
            areNotificationsEnabled = false
            Timber.w(e, "Failed to update snapshot progress notification")
          }
        }
      }
    }
    timer.end()
    Timber.d("computeSnapshots: $timer")
  }

  private fun finishShooting(timestamp: Long?, protection: SnapshotHistoryProtection?) {
    stopForeground(STOP_FOREGROUND_REMOVE)
    notificationManager.cancel(notificationIdShoot)
    if (areNotificationsEnabled) {
      val title = if (timestamp != null) R.string.noti_shoot_title_saved else protection?.titleRes ?: R.string.snapshot_history_update_failed
      val message = timestamp?.let(formatSnapshotTimestamp::invoke) ?: protection?.let { getString(it.recoveryRes) }
      builder.setProgress(0, 0, false)
        .setOngoing(false)
        .setContentTitle(getString(title))
        .setContentText(message)
      if (protection != null) builder.setStyle(NotificationCompat.BigTextStyle().bigText(message))
      notificationManager.notify(notificationIdShootSuccess, builder.build())
    }
  }

  private fun initBuilder() {
    val pi = homeNotificationIntent(action = Constants.ACTION_SNAPSHOT)
    builder.setStyle(null)
      .setContentTitle(getString(R.string.noti_shoot_title))
      .setContentText(null)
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

    internal fun request(context: Context, dropPrevious: SnapshotDropTarget?): String? {
      val id = coordinator.reserve() ?: return null
      runCatching {
        context.startForegroundService(
          Intent(context, ShootService::class.java).apply {
            action = ACTION_SHOOT_AND_STOP_AUTO
            putExtra(EXTRA_REQUEST_ID, id)
            if (dropPrevious != null) {
              putExtra(EXTRA_PREVIOUS_TIMESTAMP, dropPrevious.timestamp)
              putExtra(EXTRA_PREVIOUS_REVISION, dropPrevious.revision)
            }
          }
        ) ?: coordinator.finish(id, null)
        Handler(Looper.getMainLooper()).postDelayed({ coordinator.expireLaunch(id) }, 30000L)
      }.onFailure { e ->
        if (e !is RuntimeException) throw e
        Timber.w(e, "Failed to launch snapshot capture")
        coordinator.finish(id, null)
      }
      return id
    }
  }
}
