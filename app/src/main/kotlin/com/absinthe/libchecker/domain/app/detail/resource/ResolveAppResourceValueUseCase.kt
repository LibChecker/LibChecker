package com.absinthe.libchecker.domain.app.detail.resource

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.manifest.renderResourceOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class ResolveAppResourceValueUseCase(
  private val packageManager: PackageManager
) {

  suspend operator fun invoke(request: Request): AppResourceValue? = withContext(Dispatchers.IO) {
    val resources = runCatching {
      request.applicationInfo?.let(packageManager::getResourcesForApplication)
        ?: request.packageName?.let(packageManager::getResourcesForApplication)
    }.getOrElseRecoverable { null } ?: return@withContext null
    val resourceId = request.resourceId
    val resourceType = request.resourceType ?: runCatching {
      resources.getResourceTypeName(resourceId)
    }.getOrElseRecoverable { null } ?: return@withContext null

    runCatching {
      when (resourceType) {
        "string" -> AppResourceValue.Text(resources.getString(resourceId))

        "array" -> AppResourceValue.Text(resources.getStringArray(resourceId).contentToString())

        "bool" -> AppResourceValue.Text(resources.getBoolean(resourceId).toString())

        "xml" -> resources.getXml(resourceId).renderResourceOrNull { ensureActive() }?.let { AppResourceValue.Xml(it) }

        "drawable", "mipmap" -> AppResourceValue.DrawablePreview(
          requireNotNull(resources.getDrawable(resourceId, null))
        )

        "color" -> AppResourceValue.ColorPreview(resources.getColor(resourceId, null))

        "dimen" -> AppResourceValue.Text(resources.getDimension(resourceId).toString())

        "integer" -> AppResourceValue.Text(resources.getInteger(resourceId).toString())

        else -> null
      }
    }.getOrElseRecoverable { null }
  }

  data class Request(
    val packageName: String? = null,
    val applicationInfo: ApplicationInfo? = null,
    val resourceId: Int,
    val resourceType: String? = null
  )

  sealed class AppResourceValue {
    data class Text(val value: CharSequence) : AppResourceValue()
    data class Xml(val value: CharSequence) : AppResourceValue()
    data class DrawablePreview(val drawable: Drawable) : AppResourceValue()
    data class ColorPreview(val color: Int) : AppResourceValue()
  }
}
