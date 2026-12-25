package com.absinthe.libchecker.domain.app.detail.ui

import android.app.PendingIntent
import android.content.ClipData
import android.content.Intent
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.service.chooser.ChooserAction
import androidx.activity.ComponentActivity
import androidx.annotation.RequiresApi
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.absinthe.libchecker.BuildConfig
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.app.detail.action.IconSource
import com.absinthe.libchecker.domain.app.detail.action.prepareIconShare
import com.absinthe.libchecker.domain.app.detail.action.saveSharedIcon
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.domain.app.detail.ui.view.copyDrawable
import com.absinthe.libchecker.utils.Toasty
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import timber.log.Timber

internal const val SAVE_ICON_REQUEST = 0x4921
internal const val COPY_ICON_REQUEST = 0x4922
internal const val EXTRA_ICON_URI = "${BuildConfig.APPLICATION_ID}.extra.ICON_URI"
private const val PNG = "image/png"

internal class DetailIconShare(private val activity: ComponentActivity, private val viewModel: DetailViewModel) {
  private var preparing: Job? = null
  private var launched = false

  fun cancel() {
    preparing?.cancel()
    launched = false
  }

  fun bind(source: IconSource): (Drawable, String?) -> Unit {
    val owner = viewModel.analysisId
    val info = viewModel.packageInfoStateFlow.value
    return share@{ icon, layer ->
      if (info == null || owner != viewModel.analysisId || launched || preparing?.isCompleted == false) return@share
      if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@share
      preparing = activity.lifecycleScope.launch {
        try {
          val uri = viewModel.readPackage(info) {
            prepareIconShare(activity.applicationContext, icon.copyDrawable(), source.copy(layer = layer))
          }
          if (owner != viewModel.analysisId || activity.isFinishing) return@launch
          activity.launchIconChooser(uri)
          launched = true
        } catch (error: CancellationException) {
          throw error
        } catch (error: Exception) {
          activity.reportIconFailure(error)
        }
      }
    }
  }
}

private fun ComponentActivity.launchIconChooser(uri: Uri) {
  val send = Intent(Intent.ACTION_SEND).apply {
    type = PNG
    putExtra(Intent.EXTRA_STREAM, uri)
    clipData = ClipData.newRawUri(null, uri)
    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
  }
  val chooser = Intent.createChooser(send, null)
  if (Build.VERSION.SDK_INT >= 34) {
    val actions = arrayOf(
      iconAction(uri, COPY_ICON_REQUEST, R.drawable.ic_content_copy, android.R.string.copy),
      iconAction(uri, SAVE_ICON_REQUEST, R.drawable.ic_save_two_tone, R.string.save_icon)
    )
    chooser.putExtra(Intent.EXTRA_CHOOSER_CUSTOM_ACTIONS, actions)
  }
  startActivity(chooser)
}

// PendingIntentRecord sends activity results with caller UID -1. Keep the icon URI in a
// private string extra so ActivityCallerState doesn't check URI access for that UID.
// Extras do not distinguish PendingIntents, so give each callback its own identity.
@RequiresApi(34)
internal fun iconShareResult(uri: Uri): Intent = Intent()
  .setIdentifier(UUID.randomUUID().toString())
  .putExtra(EXTRA_ICON_URI, uri.toString())

@RequiresApi(34)
private fun ComponentActivity.iconAction(uri: Uri, requestCode: Int, icon: Int, label: Int): ChooserAction {
  val callback = checkNotNull(
    createPendingResult(requestCode, iconShareResult(uri), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
  )
  return ChooserAction.Builder(
    Icon.createWithResource(this, icon),
    getString(label),
    callback
  ).build()
}

internal fun ComponentActivity.reportIconFailure(error: Exception) {
  Timber.w(error, "Icon file operation failed")
  Toasty.showShort(this, R.string.package_operation_failed)
}

internal fun ComponentActivity.exportDetailIcon(source: Uri, destination: Uri) {
  lifecycleScope.launch {
    try {
      saveSharedIcon(applicationContext, source, destination)
    } catch (error: CancellationException) {
      throw error
    } catch (error: Exception) {
      reportIconFailure(error)
    }
  }
}
