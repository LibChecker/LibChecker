package com.absinthe.libchecker.domain.app.detail.header

import android.content.Context
import com.absinthe.libchecker.utils.harmony.ApplicationDelegate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ohos.bundle.BundleInfo
import ohos.bundle.IBundleManager

class GetHarmonyBundleInfoUseCase(context: Context) {
  private val bundleManager by lazy { ApplicationDelegate(context).iBundleManager }

  suspend operator fun invoke(packageName: String): BundleInfo? = withContext(Dispatchers.IO) {
    bundleManager?.getBundleInfo(packageName, IBundleManager.GET_BUNDLE_DEFAULT)
  }
}
