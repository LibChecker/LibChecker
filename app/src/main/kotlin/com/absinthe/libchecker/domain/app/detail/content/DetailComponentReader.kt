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
import com.absinthe.libchecker.utils.apk.ApkPreviewInfo
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import timber.log.Timber

internal class DetailComponentReader(private val installedAppRepository: InstalledAppRepository) {
  suspend fun getComponents(
    packageInfo: PackageInfo,
    isApk: Boolean,
    unresolvedFlags: Map<ComponentInfo, ArchiveComponentFlags>,
    previous: AppDetailComponents? = null
  ): AppDetailComponents = coroutineScope {
    val actionsDeferred = async(Dispatchers.IO) {
      previous?.actionsByClassName?.let { return@async it }
      val path = packageInfo.applicationInfo?.sourceDir ?: return@async null
      var complete = true
      IntentFilterUtils.readComponents(listOf(path), currentCoroutineContext()::ensureActive, { complete = false })
        .filter { it.intentFilters.isNotEmpty() }
        .associateBy(
          keySelector = { it.className },
          valueTransform = { it.actions.toList() }
        ).takeIf { complete }
    }

    // Each group performs independent per-component Binder reads. Keep the four narrow queries.
    fun read(type: Int, cached: List<StatefulComponent>?) = async(Dispatchers.IO) {
      cached ?: runCatching { packageInfo.getComponents(isApk, type, unresolvedFlags) }.getOrElseRecoverable {
        Timber.w(it)
        null
      }
    }
    val services = read(SERVICE, previous?.services)
    val activities = read(ACTIVITY, previous?.activities)
    val receivers = read(RECEIVER, previous?.receivers)
    val providers = read(PROVIDER, previous?.providers)

    AppDetailComponents(
      services = services.await(),
      activities = activities.await(),
      receivers = receivers.await(),
      providers = providers.await(),
      actionsByClassName = actionsDeferred.await()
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
  ): List<StatefulComponent>? {
    val components = componentInfoList(type)
    val source = if (components?.isNotEmpty() == true || isApk) {
      components
    } else {
      // Do not combine component flags here: huge apps can exceed Binder's
      // transaction limit when a single PackageInfo carries every component.
      val info = installedAppRepository.getPackageInfo(packageName, PackageUtils.getComponentPackageInfoFlag(type)) ?: return null
      info.componentInfoList(type)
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

// Null means unavailable, not empty. Keep the other groups when a later read retries it.
data class AppDetailComponents(
  val services: List<StatefulComponent>?,
  val activities: List<StatefulComponent>?,
  val receivers: List<StatefulComponent>?,
  val providers: List<StatefulComponent>?,
  val actionsByClassName: Map<String, List<String>>? = emptyMap()
) {
  val complete get() = services != null && activities != null && receivers != null && providers != null && actionsByClassName != null
}
