package com.absinthe.libchecker.domain.app.detail.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import com.absinthe.libchecker.R
import com.absinthe.libchecker.compat.IntentCompat

class ApkDetailActivity : BaseAppDetailActivity() {

  internal val analyzedPackage get() = if (viewModel.isPackageInfoAvailable()) viewModel.packageInfo.packageName else null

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

  override fun onDetailCreated(savedInstanceState: Bundle?) = Unit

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
    showLoadingDialog()
    viewModel.loadApkPreview(url, attaching)
  }
}
