package com.absinthe.libchecker.domain.app.detail.content

import android.content.Context
import android.content.pm.ComponentInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.DEX
import com.absinthe.libchecker.annotation.ET_DYN
import com.absinthe.libchecker.annotation.ET_NOT_ELF
import com.absinthe.libchecker.annotation.ET_NOT_SET
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.annotation.STATIC
import com.absinthe.libchecker.constant.AbilityType
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.app.detail.model.DISABLED
import com.absinthe.libchecker.domain.app.detail.model.EXPORTED
import com.absinthe.libchecker.domain.app.detail.model.LibStringItem
import com.absinthe.libchecker.domain.app.detail.model.LibStringItemChip
import com.absinthe.libchecker.domain.app.detail.model.NativeLibraryItemDisplayData
import com.absinthe.libchecker.domain.app.detail.model.StatefulComponent
import com.absinthe.libchecker.domain.app.detail.trace.TRACE_DETAIL_NATIVE_CHIP_LIST
import com.absinthe.libchecker.domain.app.detail.trace.TRACE_DETAIL_NATIVE_RULE_MATCH
import com.absinthe.libchecker.domain.app.model.FileSizeFormatter
import com.absinthe.libchecker.domain.app.model.PackageInfoFormatter
import com.absinthe.libchecker.domain.app.packageinfo.ArchiveComponentFlags
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.domain.rules.matchComponentRule
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.apk.ApkPreviewInfo
import com.absinthe.libchecker.utils.apk.ArtifactRevision
import com.absinthe.libchecker.utils.apk.PackageSignatureReader.getArchiveSignatures
import com.absinthe.libchecker.utils.apk.PackageSignatureReader.getSignatures
import com.absinthe.libchecker.utils.dex.DexArchiveScanner
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer.PAGE_SIZE_16_KB
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.extensions.getStatefulPermissionsList
import com.absinthe.libchecker.utils.extensions.maybeResourceId
import com.absinthe.libchecker.utils.harmony.ApplicationDelegate
import com.absinthe.libchecker.utils.traceSuspendSection
import com.absinthe.rulesbundle.Rule
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import ohos.bundle.AbilityInfo
import ohos.bundle.IBundleManager
import timber.log.Timber

private const val NATIVE_ACTIVITY_LABEL = "NativeActivity"
private const val ZYGOTE_PRELOAD_NATIVE_LIB_LABEL = "PRELOAD"
private const val LIVE_UPDATE_NOTIFICATION_PERMISSION = "android.permission.POST_PROMOTED_NOTIFICATIONS"

class DetailContentResolver(
  private val context: Context,
  private val sizes: FileSizeFormatter,
  private val installedAppRepository: InstalledAppRepository,
  internal val ruleCatalog: RuleCatalog
) {
  private val nativeReader = DetailNativeLibraryReader(installedAppRepository)
  private val componentReader = DetailComponentReader(installedAppRepository)

  internal fun fresh() = DetailContentResolver(context, sizes, installedAppRepository, ruleCatalog)

  internal fun getNativeLibraries(
    packageInfo: PackageInfo,
    apkPreviewInfo: ApkPreviewInfo?,
    isApk: Boolean,
    isApkPreview: Boolean,
    abi: Int
  ): AppDetailNativeLibraries {
    val source = when {
      isApkPreview -> AnalysisSource.Preview(packageInfo)
      isApk -> AnalysisSource.Archive(packageInfo)
      else -> AnalysisSource.Installed(packageInfo)
    }
    return nativeReader.getNativeLibraries(source, apkPreviewInfo, abi) {}
  }

  internal suspend fun getNativeLibraries(
    source: AnalysisSource,
    apkPreviewInfo: ApkPreviewInfo?,
    abi: Int
  ) = nativeReader.getNativeLibraries(source, apkPreviewInfo, abi, currentCoroutineContext()::ensureActive)

  internal suspend fun inferNativeGroups(
    source: AnalysisSource,
    tab: String,
    items: List<LibStringItemChip>,
    revision: ArtifactRevision,
    labels: suspend () -> Map<Rule, String>?
  ): NativeSdkScan.Result? = withContext(Dispatchers.IO) {
    val check = currentCoroutineContext()::ensureActive
    runCatching {
      // Do not undo a negative native validation with a weaker ELF-based suggestion.
      val excluded = items.filter { it.rule == null && ruleCatalog.requiresNativeLibValidation(it.item.name) }
        .mapTo(mutableSetOf()) { it.item.name }
      NativeSdkScan(check, nativeReader::storedOffsets).infer(source, tab, items, revision, labels, excluded)
    }.getOrElseRecoverable {
      Timber.w(it, "Incomplete SDK evidence for %s", tab)
      null
    }
  }

  internal suspend fun buildChipList(
    source: AnalysisSource,
    apkPreviewInfo: ApkPreviewInfo?,
    tab: String,
    items: List<LibStringItem>,
    sortBySize: Boolean,
    onIncomplete: () -> Unit = {}
  ): List<LibStringItemChip> = traceSuspendSection(TRACE_DETAIL_NATIVE_CHIP_LIST) {
    val resolvedItems = nativeReader.resolveNativeLibItemsForTab(
      source = source,
      apkPreviewInfo = apkPreviewInfo,
      tab = tab,
      items = items,
      checkCancelled = currentCoroutineContext()::ensureActive,
      onIncomplete = onIncomplete
    )
    if (resolvedItems.isEmpty()) {
      return@traceSuspendSection emptyList()
    }

    val metadata = nativeReader.getNativeMetadata(source, apkPreviewInfo, onIncomplete)
    val nativeLibNames = resolvedItems.map { it.name }
    val rulesByNativeLibName = traceSuspendSection(TRACE_DETAIL_NATIVE_RULE_MATCH) {
      ruleCatalog.getNativeRules(nativeLibNames, source, onIncomplete)
    }
    val chipList = resolvedItems.map {
      val rule = rulesByNativeLibName[it.name]
      val labels = mutableListOf<String>().apply {
        if (it.name in metadata.nativeActivityLibNames) {
          add(NATIVE_ACTIVITY_LABEL)
        }
        if (it.name in metadata.preloadNativeLibNames) {
          add(ZYGOTE_PRELOAD_NATIVE_LIB_LABEL)
        }
      }
      LibStringItemChip(
        item = it,
        rule = rule,
        labels = labels,
        nativeDisplayData = buildNativeLibraryItemDisplayData(it, labels)
      )
    }.toMutableList()

    if (sortBySize) {
      chipList.sortWith { a, b -> b.item.size.compareTo(a.item.size) }
    } else {
      chipList.sortWith { a, b ->
        val ruleCompare = (b.rule != null).compareTo(a.rule != null)
        if (ruleCompare != 0) ruleCompare else b.item.size.compareTo(a.item.size)
      }
    }
    chipList
  }

  suspend fun getComponentChips(
    packageInfo: PackageInfo,
    isApk: Boolean,
    unresolvedFlags: Map<ComponentInfo, ArchiveComponentFlags> = emptyMap()
  ): AppDetailComponentChips {
    return matchComponents(
      componentReader.getComponents(if (isApk) AnalysisSource.Archive(packageInfo) else AnalysisSource.Installed(packageInfo), unresolvedFlags),
      packageInfo.packageName
    )
  }

  internal suspend fun readComponents(
    source: AnalysisSource,
    preview: ApkPreviewInfo?,
    unresolvedFlags: Map<ComponentInfo, ArchiveComponentFlags>,
    previous: AppDetailComponents?
  ): AppDetailComponents = when (source) {
    is AnalysisSource.Preview -> componentReader.getComponents(requireNotNull(preview))
    else -> componentReader.getComponents(source, unresolvedFlags, previous)
  }

  internal suspend fun matchComponents(components: AppDetailComponents, packageName: String): AppDetailComponentChips = coroutineScope {
    val ruleCache = ConcurrentHashMap<String, RuleBox>()

    suspend fun getRuleCached(name: String, @LibType type: Int, regex: Boolean): Rule? {
      val key = "$type:$regex:$name"
      ruleCache[key]?.let { return it.rule }
      val resolved = ruleCatalog.getRule(name, type, regex)
      ruleCache.putIfAbsent(key, RuleBox(resolved))
      return resolved
    }

    suspend fun StatefulComponent.toChip(@LibType componentType: Int): LibStringItemChip {
      val rule = matchComponentRule(componentName, componentType, ::getRuleCached) {
        val fullName = if (componentName.startsWith(".")) packageName + componentName else componentName
        components.actionsByComponent[componentType to fullName].orEmpty()
      }

      val source = when {
        !enabled -> DISABLED
        exported == true -> EXPORTED
        else -> null
      }

      return LibStringItemChip(
        LibStringItem(
          name = componentName,
          source = source,
          process = processName.takeIf { it.isNotEmpty() }
        ),
        rule
      )
    }

    val services = components.services.orEmpty()
    val activities = components.activities.orEmpty()
    val receivers = components.receivers.orEmpty()
    val providers = components.providers.orEmpty()
    val servicesDeferred = async { services.map { it.toChip(SERVICE) } }
    val activitiesDeferred = async { activities.map { it.toChip(ACTIVITY) } }
    val receiversDeferred = async { receivers.map { it.toChip(RECEIVER) } }
    val providersDeferred = async { providers.map { it.toChip(PROVIDER) } }

    AppDetailComponentChips(
      services = servicesDeferred.await(),
      activities = activitiesDeferred.await(),
      receivers = receiversDeferred.await(),
      providers = providersDeferred.await(),
      processNames = sequenceOf(services, activities, receivers, providers)
        .flatten()
        .map { it.processName }
        .filter { it.isNotEmpty() }
        .toSet()
    )
  }

  private class RuleBox(val rule: Rule?)

  fun getAbilityChips(packageName: String): Map<Int, List<LibStringItemChip>> {
    val abilities = ApplicationDelegate(context).iBundleManager?.getBundleInfo(
      packageName,
      IBundleManager.GET_BUNDLE_WITH_ABILITIES
    )?.abilityInfos ?: return emptyMap()

    return mapOf(
      AbilityType.PAGE to abilities.asSequence().toAbilityChips(AbilityInfo.AbilityType.PAGE),
      AbilityType.SERVICE to abilities.asSequence().toAbilityChips(AbilityInfo.AbilityType.SERVICE),
      AbilityType.WEB to abilities.asSequence().toAbilityChips(AbilityInfo.AbilityType.WEB),
      AbilityType.DATA to abilities.asSequence().toAbilityChips(AbilityInfo.AbilityType.DATA)
    )
  }

  private fun Sequence<AbilityInfo>.toAbilityChips(
    abilityType: AbilityInfo.AbilityType
  ): List<LibStringItemChip> {
    return filter { it.type == abilityType }
      .map { ability ->
        LibStringItemChip(
          LibStringItem(
            name = ability.className,
            source = DISABLED.takeIf { !ability.enabled }
          ),
          null
        )
      }
      .toList()
  }

  internal fun readDex(packageInfo: PackageInfo): Collection<LibStringItem> {
    return runCatching {
      DexArchiveScanner.getDexList(packageInfo)
    }.onFailure {
      Timber.e(it)
    }.getOrDefault(emptyList())
  }

  internal suspend fun matchLibraries(
    items: Collection<LibStringItem>,
    @LibType type: Int
  ): List<LibStringItemChip> {
    require(type == DEX || type == STATIC)
    return items.map {
      LibStringItemChip(it, ruleCatalog.getRule(it.name, type, type == DEX))
    }
  }

  fun getMetadataChips(
    packageInfo: PackageInfo,
    apkPreviewInfo: ApkPreviewInfo?,
    isApkPreview: Boolean
  ): List<LibStringItemChip> {
    val items = if (!isApkPreview && apkPreviewInfo == null) {
      getInstalledMetadataChips(packageInfo)
    } else {
      apkPreviewInfo?.metadata.orEmpty()
        .map { metadata ->
          var flag = 0L
          val value = if (metadata.value is Long || (metadata.value as? String)?.maybeResourceId() == true) {
            flag = -1
            null
          } else {
            metadata.value.toString()
          }
          LibStringItemChip(
            LibStringItem(metadata.key, flag, value),
            null
          )
        }
    }.toMutableList()

    items.sortByDescending { it.item.name }
    return items
  }

  private fun getInstalledMetadataChips(packageInfo: PackageInfo): List<LibStringItemChip> {
    val applicationInfo = packageInfo.applicationInfo ?: return emptyList()
    val metadata = applicationInfo.metaData ?: return emptyList()
    val appResources = runCatching {
      context.packageManager.getResourcesForApplication(applicationInfo)
    }.getOrNull()

    return metadata.keySet().asSequence()
      .map { key ->
        @Suppress("DEPRECATION")
        val value = metadata.get(key).toString()
        val resourceId = value.toResourceIdOrNull()
        val displayValue = resourceId?.let { id ->
          runCatching {
            appResources?.getResourceName(id)
          }.getOrNull()
        } ?: value
        val resourceType = resourceId?.let { id ->
          runCatching {
            appResources?.getResourceTypeName(id)
          }.getOrNull()
        }

        LibStringItemChip(
          LibStringItem(key, resourceId?.toLong() ?: 0L, displayValue),
          null,
          listOfNotNull(resourceType)
        )
      }
      .toList()
  }

  private fun String.toResourceIdOrNull(): Int? {
    return takeIf(String::maybeResourceId)
      ?.toLongOrNull()
      ?.takeIf { id -> id in Int.MIN_VALUE..Int.MAX_VALUE }
      ?.toInt()
      ?.takeIf { id -> id ushr 24 != 0 }
  }

  fun getPermissionChips(
    packageInfo: PackageInfo,
    apkPreviewInfo: ApkPreviewInfo?,
    isApk: Boolean,
    isApkPreview: Boolean
  ): AppDetailPermissionChips {
    val items = if (!isApkPreview && apkPreviewInfo == null) {
      packageInfo.getStatefulPermissionsList().asSequence()
        .map { permission ->
          val granted = permission.second && !isApk
          LibStringItemChip(
            LibStringItem(
              name = permission.first,
              size = if (granted) PackageInfo.REQUESTED_PERMISSION_GRANTED.toLong() else 0,
              source = if (permission.first.contains("maxSdkVersion")) DISABLED else null,
              process = if (granted) PackageInfo.REQUESTED_PERMISSION_GRANTED.toString() else null
            ),
            null
          )
        }
    } else {
      apkPreviewInfo?.permissions.orEmpty().asSequence()
        .map { permission ->
          LibStringItemChip(
            LibStringItem(name = permission, size = 0, source = null, process = null),
            null
          )
        }
    }.toMutableList()

    items.sortByDescending { it.item.name }
    return AppDetailPermissionChips(
      items = items,
      hasLiveUpdateNotification = items.any { it.item.name == LIVE_UPDATE_NOTIFICATION_PERMISSION }
    )
  }

  suspend fun getSignatureChips(
    packageInfo: PackageInfo,
    isApk: Boolean
  ): AppDetailSignatures = withContext(Dispatchers.IO) {
    runCatching {
      @Suppress("InlinedApi", "DEPRECATION")
      val flags = PackageManager.GET_SIGNATURES or PackageManager.GET_SIGNING_CERTIFICATES
      val signatures = if (!isApk) {
        installedAppRepository.getPackageInfo(packageInfo.packageName, flags)
          ?.getSignatures(context)
      } else {
        packageInfo.getArchiveSignatures(context, flags)
      }
      AppDetailSignatures(signatures.orEmpty().map { LibStringItemChip(it, null) }.toList(), verificationUnavailable = signatures == null)
    }.onFailure { Timber.e(it) }.getOrDefault(AppDetailSignatures(emptyList(), verificationUnavailable = true))
  }

  internal fun readStaticLibraries(packageInfo: PackageInfo): List<LibStringItem> {
    if (packageInfo.applicationInfo?.sharedLibraryFiles.isNullOrEmpty()) return emptyList()
    return PackageUtils.getStaticLibs(packageInfo)
  }

  private fun buildNativeLibraryItemDisplayData(
    item: LibStringItem,
    labels: List<String>
  ): NativeLibraryItemDisplayData {
    val elfInfo = item.elfInfo
    return NativeLibraryItemDisplayData(
      sizeText = PackageInfoFormatter.sizeToString(context, sizes, item),
      labels = buildList {
        if (elfInfo.elfType != ET_NOT_SET && elfInfo.elfType != ET_DYN) {
          add(PackageInfoFormatter.elfTypeToString(elfInfo.elfType))
        }
        if (elfInfo.elfType != ET_NOT_ELF) {
          if (elfInfo.pageSize > 0 && elfInfo.pageSize % PAGE_SIZE_16_KB == 0) {
            add("16 KB")
          }
          getZipAlignmentText(elfInfo.zipAlignment)?.let(::add)
        }
        addAll(labels)
      }
    )
  }

  private fun getZipAlignmentText(zipAlignment: Long): String? {
    if (zipAlignment <= 0L || zipAlignment >= PAGE_SIZE_16_KB) {
      return null
    }
    return if (zipAlignment >= 1024L && zipAlignment % 1024L == 0L) {
      "${zipAlignment / 1024}KB ZIPALIGN"
    } else {
      "${zipAlignment}B ZIPALIGN"
    }
  }
}

data class AppDetailComponentChips(
  val services: List<LibStringItemChip>,
  val activities: List<LibStringItemChip>,
  val receivers: List<LibStringItemChip>,
  val providers: List<LibStringItemChip>,
  val processNames: Set<String>
)

data class AppDetailPermissionChips(
  val items: List<LibStringItemChip>,
  val hasLiveUpdateNotification: Boolean
)

data class AppDetailSignatures(val items: List<LibStringItemChip>, val verificationUnavailable: Boolean = false)
