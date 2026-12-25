package com.absinthe.libchecker.domain.app.detail.ui.controller

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.appcompat.app.ActionBar
import androidx.fragment.app.FragmentActivity
import com.absinthe.libchecker.constant.options.AdvancedOptions
import com.absinthe.libchecker.domain.app.detail.header.DetailHeaderRenderState
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.domain.app.detail.ui.DetailHeaderBinder
import com.absinthe.libchecker.utils.Toasty
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.CollapsingToolbarLayout
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import timber.log.Timber

class DetailHeaderController(
  private val activity: FragmentActivity,
  private val supportActionBar: () -> ActionBar?,
  private val collapsingToolbar: CollapsingToolbarLayout,
  private val headerLayout: AppBarLayout,
  private val updateToolbarCollapse: (Float) -> Unit,
  private val headerBinder: DetailHeaderBinder,
  private val viewModel: DetailViewModel,
  private val coroutineScope: CoroutineScope,
  private val isDisplayOptionEnabled: (Int) -> Boolean
) {
  private var state: DetailHeaderRenderState? = null
  private var applicationInfo: ApplicationInfo? = null
  private var extraInfoJob: Job? = null
  private val offsetChangedListener = AppBarLayout.OnOffsetChangedListener { appBarLayout, verticalOffset ->
    val totalScrollRange = appBarLayout.totalScrollRange
    val collapseFraction = if (totalScrollRange > 0) {
      abs(verticalOffset).toFloat() / totalScrollRange
    } else {
      0f
    }
    updateToolbarCollapse(collapseFraction)
    headerLayout.isLifted = totalScrollRange > 0 && abs(verticalOffset) >= totalScrollRange
  }

  init {
    collapsingToolbar.isTitleEnabled = false
    headerLayout.addOnOffsetChangedListener(offsetChangedListener)
  }

  fun bind(
    packageInfo: PackageInfo,
    apkAnalyticsMode: Boolean,
    renderId: Int
  ): DetailHeaderRenderState? {
    extraInfoJob?.cancel()
    return runCatching {
      val renderState = DetailHeaderRenderState(
        renderId = renderId,
        title = viewModel.buildAppDetailHeaderTitleData(packageInfo, apkAnalyticsMode)
      )
      state = renderState
      applicationInfo = packageInfo.applicationInfo
      supportActionBar()?.title = null
      collapsingToolbar.also {
        it.setOnApplyWindowInsetsListener(null)
        it.isTitleEnabled = false
      }
      headerBinder.bind(renderState, applicationInfo)
      bindExtraInfo(packageInfo, renderState)
      renderState
    }.getOrElse { e ->
      if (e !is Exception) throw e
      handleBindingError(e)
      null
    }
  }

  fun release() {
    extraInfoJob?.cancel()
    extraInfoJob = null
    state = null
    applicationInfo = null
    headerLayout.removeOnOffsetChangedListener(offsetChangedListener)
  }

  private fun bindExtraInfo(
    packageInfo: PackageInfo,
    initialState: DetailHeaderRenderState
  ) {
    extraInfoJob = coroutineScope.launch {
      runCatching {
        val extraInfo = viewModel.buildAppDetailHeaderExtraInfo(
          packageInfo = packageInfo,
          showAndroidVersion = isDisplayOptionEnabled(AdvancedOptions.SHOW_ANDROID_VERSION)
        )
        if (viewModel.tabs.session != initialState.renderId) return@launch
        val currentState = state ?: return@launch
        val updatedState = currentState.withExtraInfo(initialState.renderId, extraInfo)
        if (updatedState === currentState) {
          return@launch
        }
        state = updatedState
        headerBinder.bind(updatedState, applicationInfo)
      }.getOrElseRecoverable { e ->
        if (viewModel.tabs.session == initialState.renderId) handleBindingError(e)
      }
    }
  }

  private fun handleBindingError(error: Exception) {
    Timber.e(error)
    Toasty.showLong(activity, error.toString())
    activity.finish()
  }
}
