package com.absinthe.libchecker.domain.app.detail.content

import android.content.pm.ComponentInfo
import android.content.pm.PackageInfo
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.domain.app.detail.model.StatefulComponent
import com.absinthe.libchecker.domain.app.packageinfo.ArchiveComponentFlags
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.utils.IntentFilterUtils
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.ParsedIntentFilter
import com.absinthe.libchecker.utils.apk.ApkPreviewInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

internal class DetailComponentReader(private val installedAppRepository: InstalledAppRepository) {
  suspend fun getComponents(
    packageInfo: PackageInfo,
    isApk: Boolean,
    unresolvedFlags: Map<ComponentInfo, ArchiveComponentFlags>
  ): AppDetailComponents = coroutineScope {
    val intentFiltersDeferred = async(Dispatchers.IO) {
      packageInfo.applicationInfo?.sourceDir
        ?.let { sourceDir ->
          IntentFilterUtils.parseComponentsFromApk(sourceDir)
            .associateBy(
              keySelector = { it.className },
              valueTransform = { it.intentFilters }
            )
        }
        .orEmpty()
    }

    // Each group performs independent per-component Binder reads. Keep the four narrow queries.
    fun read(type: Int) = async(Dispatchers.IO) { packageInfo.getComponents(isApk, type, unresolvedFlags) }
    val services = read(SERVICE)
    val activities = read(ACTIVITY)
    val receivers = read(RECEIVER)
    val providers = read(PROVIDER)

    AppDetailComponents(
      services = services.await(),
      activities = activities.await(),
      receivers = receivers.await(),
      providers = providers.await(),
      intentFiltersByClassName = intentFiltersDeferred.await()
    )
  }

  fun getComponents(previewInfo: ApkPreviewInfo): AppDetailComponents {
    return AppDetailComponents(
      services = PackageUtils.getComponentList(previewInfo.packageName, previewInfo.services, true),
      activities = PackageUtils.getComponentList(previewInfo.packageName, previewInfo.activities, true),
      receivers = PackageUtils.getComponentList(previewInfo.packageName, previewInfo.receivers, true),
      providers = PackageUtils.getComponentList(previewInfo.packageName, previewInfo.providers, true)
    )
  }

  private fun PackageInfo.getComponents(
    isApk: Boolean,
    @LibType type: Int,
    unresolvedFlags: Map<ComponentInfo, ArchiveComponentFlags>
  ): List<StatefulComponent> {
    val components = componentInfoList(type)
    val source = if (components?.isNotEmpty() == true || isApk) {
      components
    } else {
      // Do not combine component flags here: huge apps can exceed Binder's
      // transaction limit when a single PackageInfo carries every component.
      installedAppRepository.getPackageInfo(packageName, PackageUtils.getComponentPackageInfoFlag(type))
        ?.componentInfoList(type)
    }

    return PackageUtils.getComponentList(
      packageName,
      source,
      isSimpleName = true,
      includeEnabledOverrides = !isApk,
      unresolvedFlags = unresolvedFlags
    )
  }

  private fun PackageInfo.componentInfoList(@LibType type: Int): Array<out ComponentInfo>? {
    return when (type) {
      SERVICE -> services
      ACTIVITY -> activities
      RECEIVER -> receivers
      PROVIDER -> providers
      else -> null
    }
  }
}

data class AppDetailComponents(
  val services: List<StatefulComponent>,
  val activities: List<StatefulComponent>,
  val receivers: List<StatefulComponent>,
  val providers: List<StatefulComponent>,
  val intentFiltersByClassName: Map<String, List<ParsedIntentFilter>> = emptyMap()
)
