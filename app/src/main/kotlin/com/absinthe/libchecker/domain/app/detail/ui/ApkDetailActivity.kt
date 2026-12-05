package com.absinthe.libchecker.domain.app.detail.ui

import android.content.Intent
import android.content.pm.PackageInfo
import android.net.Uri
import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import com.absinthe.libchecker.compat.IntentCompat
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel.ApkPreviewResult
import com.absinthe.libchecker.utils.Toasty
import kotlinx.coroutines.launch
import timber.log.Timber

class ApkDetailActivity : BaseAppDetailActivity() {

  override val apkAnalyticsMode: Boolean = true
  override fun requirePackageName() = loadedApkPath

  override fun fallbackSource(): String? {
    val uri = if (intent.action == Intent.ACTION_SEND) IntentCompat.getParcelableExtra<Uri>(intent, Intent.EXTRA_STREAM) else intent.data
    return uri?.takeIf { it.scheme == "content" }?.toString()
  }

  internal override fun prepareLaunch(fallback: String?): Boolean {
    val uri = fallback?.let(Uri::parse) ?: return true
    if (uri.scheme == "content") setIntent(Intent(Intent.ACTION_VIEW, uri))
    return true
  }

  override fun onDetailCreated(savedInstanceState: Bundle?) {
    lifecycleScope.launch {
      viewModel.apkPreviewResults.collect(::handleApkPreviewResult)
    }
  }

  override fun loadParentDetail() {
    intent?.let { i ->
      when {
        i.action == Intent.ACTION_SEND -> {
          IntentCompat.getParcelableExtra<Uri>(intent, Intent.EXTRA_STREAM)?.let { stream ->
            loadApkFile(stream)
          } ?: run {
            intent.getStringExtra(Intent.EXTRA_TEXT)?.let { url ->
              initAPKPreview(url)
            } ?: run {
              finish()
            }
          }
        }

        i.data?.scheme == "content" -> {
          loadApkFile(i.data!!)
        }

        else -> {
          finish()
        }
      }
    } ?: run {
      finish()
    }
  }

  private fun initAPKPreview(url: String) {
    Timber.d("initAPKPreview: $url")
    showLoadingDialog()
    viewModel.loadApkPreview(url)
  }

  private fun handleApkPreviewResult(loadResult: ApkPreviewResult) {
    loadResult.result.onFailure {
      Timber.w(it, "Failed to preview APK from URL: ${loadResult.url}")
      dismissLoadingDialog()
      Toasty.showLong(this@ApkDetailActivity, it.toString())
      finish()
    }.getOrNull() ?: return

    onPackageInfoAvailable(PackageInfo(), null)
    dismissLoadingDialog()
  }
}
