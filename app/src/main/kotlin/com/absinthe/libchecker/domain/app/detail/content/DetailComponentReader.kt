package com.absinthe.libchecker.domain.app.detail.content

import android.content.pm.ComponentInfo
import android.content.pm.PackageInfo
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.app.detail.model.StatefulComponent
import com.absinthe.libchecker.domain.app.packageinfo.ArchiveComponentFlags
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.utils.IntentFilterUtils
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.actionsByComponent
import com.absinthe.libchecker.utils.apk.ApkPreviewInfo
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import timber.log.Timber

internal class DetailComponentReader(private val installedAppRepository: InstalledAppRepository) {
  suspend fun getComponents(
    source: AnalysisSource,
    unresolvedFlags: Map<ComponentInfo, ArchiveComponentFlags>,
    previous: AppDetailComponents? = null
  ): AppDetailComponents = coroutineScope {
    val isApk = source is AnalysisSource.Archive
    val archive = if (source is AnalysisSource.Archive && !source.info.applicationInfo?.splitSourceDirs.isNullOrEmpty()) {
      withContext(Dispatchers.IO) {
        val check = coroutineContext::ensureActive
        source.declarations.read(source.resolveApks(check), check)
      }
    } else {
      null
    }
    val packageInfo = archive?.info ?: source.info
    val reusable = previous.takeIf { archive == null }
    val actionsDeferred = async(Dispatchers.IO) {
      if (reusable?.actionsComplete == true) return@async reusable.actionsByComponent to true
      var complete = archive == null || (archive.complete && archive.members.complete)
      val check = currentCoroutineContext()::ensureActive
      val actions = if (archive == null) {
        IntentFilterUtils.readComponents(source, check) { complete = false }
      } else {
        IntentFilterUtils.readComponents(archive.members.files.map { it.path }, check, { complete = false })
      }
      actions.actionsByComponent() to (complete && archive?.members?.revision?.isCurrent() != false)
    }

    // Each group performs independent per-component Binder reads. Keep the four narrow queries.
    fun read(type: Int, cached: List<StatefulComponent>?) = async(Dispatchers.IO) {
      cached ?: runCatching { packageInfo.getComponents(isApk, type, archive?.flags ?: unresolvedFlags) }.getOrElseRecoverable {
        Timber.w(it)
        null
      }
    }
    val services = read(SERVICE, reusable?.services)
    val activities = read(ACTIVITY, reusable?.activities)
    val receivers = read(RECEIVER, reusable?.receivers)
    val providers = read(PROVIDER, reusable?.providers)

    val (actions, actionsComplete) = actionsDeferred.await()
    AppDetailComponents(
      services = services.await(),
      activities = activities.await(),
      receivers = receivers.await(),
      providers = providers.await(),
      actionsByComponent = actions,
      actionsComplete = actionsComplete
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
  val actionsByComponent: Map<Pair<Int, String>, Set<String>> = emptyMap(),
  val actionsComplete: Boolean = true
) {
  val complete get() = services != null && activities != null && receivers != null && providers != null && actionsComplete
}
