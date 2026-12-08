package com.absinthe.libchecker.domain.app.detail.ui.controller

import android.content.pm.PackageInfo
import com.absinthe.libchecker.database.entity.Features
import com.absinthe.libchecker.domain.app.detail.model.DetailExtraBean
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.domain.app.detail.ui.DetailTabSpecBuilder
import com.absinthe.libchecker.domain.app.model.VersionedFeature
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

class DetailPackageContentController(
  private val viewModel: DetailViewModel,
  private val coroutineScope: CoroutineScope,
  private val tabSpecBuilder: DetailTabSpecBuilder,
  private val tabController: DetailTabController,
  private val staticLibraryTitle: () -> CharSequence
) {

  fun bind(
    packageInfo: PackageInfo,
    extraBean: DetailExtraBean?,
    packageName: String,
    isHarmonyMode: Boolean,
    uiGeneration: Int,
    reuse: Boolean = false
  ) {
    val tabSpec = tabSpecBuilder.build(
      isHarmonyMode = isHarmonyMode,
      isApkPreview = viewModel.isApkPreview
    )
    viewModel.tabs.bind(packageName, tabSpec.types, isHarmonyMode)
    tabController.setup(
      packageName = packageName,
      session = uiGeneration,
      tabSpec = tabSpec
    )

    coroutineScope.launch {
      viewModel.tabs.state.takeWhile { it.session == uiGeneration }
        .map { it.selectedType to (it.hasStatic == true) }
        .distinctUntilChanged()
        .collect { (type, hasStatic) -> tabController.render(type, hasStatic, staticLibraryTitle) }
    }
    if (!reuse) initFeatureItems(packageInfo, extraBean?.features ?: -1, uiGeneration)
  }

  private fun initFeatureItems(
    packageInfo: PackageInfo,
    featureMask: Int,
    uiGeneration: Int
  ) {
    if (viewModel.isApkPreview) {
      viewModel.emitFeature(VersionedFeature(Features.Ext.APPLICATION_PROP))
    } else {
      viewModel.setFeatureLoading(true)
      if (uiGeneration == viewModel.tabs.session) {
        viewModel.initFeatures(packageInfo, featureMask)
      }
    }
  }
}
