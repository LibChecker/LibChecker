package com.absinthe.libchecker.domain.app.list

import android.content.pm.PackageManager
import androidx.core.graphics.drawable.toBitmap
import com.google.android.material.color.DynamicColorsOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber

class GetAppLightColorUseCase(private val packageManager: PackageManager) {
  suspend operator fun invoke(packageName: String): Int? = withContext(Dispatchers.IO) {
    try {
      val icon = packageManager.getApplicationIcon(packageName).toBitmap(48, 48)
      DynamicColorsOptions.Builder().setContentBasedSource(icon).build().contentBasedSeedColor
    } catch (e: PackageManager.NameNotFoundException) {
      null
    } catch (e: RuntimeException) {
      Timber.w(e, "Unable to sample app icon")
      null
    }
  }
}
