package com.absinthe.libchecker.domain.statistics.reference.usecase

import android.content.pm.ApplicationInfo
import android.content.pm.ComponentInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.absinthe.libchecker.annotation.ACTION
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.DEX
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.annotation.METADATA
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.PACKAGE
import com.absinthe.libchecker.annotation.PERMISSION
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.annotation.SHARED_UID
import com.absinthe.libchecker.constant.options.LibReferenceOptions
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.app.model.sameInstalledVersion
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.domain.statistics.reference.TRACE_REFERENCE_BUILD_INDEX
import com.absinthe.libchecker.domain.statistics.reference.TRACE_REFERENCE_LOAD_BATCH
import com.absinthe.libchecker.domain.statistics.reference.TRACE_REFERENCE_MATCH_RULES
import com.absinthe.libchecker.domain.statistics.reference.model.LibReferenceItem
import com.absinthe.libchecker.domain.statistics.reference.traceReferenceComputeTypeName
import com.absinthe.libchecker.utils.FreezeUtils
import com.absinthe.libchecker.utils.IntentFilterUtils
import com.absinthe.libchecker.utils.dex.DexArchiveScanner
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.extensions.isArchivedPackage
import com.absinthe.libchecker.utils.traceSection
import com.absinthe.libchecker.utils.traceSuspendSection
import java.lang.ref.WeakReference
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import timber.log.Timber

// Even when fewer than half the packages change, avoid hundreds of individual
// Binder calls per type. Keep small deltas within one 32-package work unit.
private const val MAX_INDIVIDUAL_LOOKUPS_PER_TYPE = 32

class ComputeLibReferenceUseCase(
  private val installedAppRepository: InstalledAppRepository,
  private val ruleCatalog: RuleCatalog
) {

  val applicationRevision = installedAppRepository.applicationRevision

  suspend fun buildIndex(
    config: ReferenceConfig,
    onProgress: (Int) -> Unit
  ): ReferenceIndex? = buildIndex(config, null, onProgress)

  internal suspend fun buildIndex(
    config: ReferenceConfig,
    inventory: List<PackageInfo>?,
    onProgress: (Int) -> Unit
  ): ReferenceIndex? = traceSuspendSection(TRACE_REFERENCE_BUILD_INDEX) {
    currentCoroutineContext().ensureActive()
    val targets = inventory ?: installedAppRepository.getApplicationList()
    currentCoroutineContext().ensureActive()
    val packageInfoByName = targets.associateByTo(HashMap(targets.size)) { it.packageName }
    val revision = applicationRevision.value
    val sources = sources(targets, config)
    val index = ReferenceMembership.Builder()
    val types = getSelectedLibReferenceTypes(config.options)
    if (targets.isEmpty() || types.isEmpty()) {
      return@traceSuspendSection ReferenceIndex(index.build(), sources, config, revision)
    }
    val basePackageInfoCache = HashMap<String, PackageInfo>()
    val progress = ReferenceProgress(targets.size * types.size, onProgress)

    fun getBasePackageInfo(packageName: String): PackageInfo? {
      basePackageInfoCache[packageName]?.let { return it }
      return packageInfoByName[packageName]
        ?: installedAppRepository.getPackageInfo(packageName)
          ?.also { basePackageInfoCache[packageName] = it }
    }

    progress.start()

    fun createPackageInfoResolver(@LibType type: Int, checkCancelled: () -> Unit): (String) -> PackageInfo? {
      checkCancelled()
      val flags = getPackageInfoFlags(type) ?: return ::getBasePackageInfo
      val batchByPackageName = loadBatch(flags, checkCancelled)
      val fallbackCache = HashMap<String, PackageInfo?>()
      return { packageName ->
        batchByPackageName[packageName] ?: if (fallbackCache.containsKey(packageName)) {
          fallbackCache[packageName]
        } else {
          readReferencePackage(packageInfoByName.getValue(packageName), flags).also {
            fallbackCache[packageName] = it
          }
        }
      }
    }

    // Keep each batch and its fallback cache on this synchronous call's stack. Only
    // reference names/package names escape into the index before the next type loads.
    fun computeInternal(@LibType type: Int, coroutineContext: CoroutineContext): Boolean {
      val getPackageInfo = createPackageInfoResolver(type, coroutineContext::ensureActive)
      for (target in targets) {
        if (!coroutineContext.isActive) {
          return false
        }

        val applicationInfo = target.applicationInfo
        if (applicationInfo == null) {
          progress.advance()
          continue
        }
        if (!config.showSystemApps && (applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) > 0) {
          progress.advance()
          continue
        }

        scanOne(index, target, type, getPackageInfo, coroutineContext::ensureActive)
        coroutineContext.ensureActive()
        progress.advance()
      }
      return true
    }

    for (type in types) {
      val completed = traceSuspendSection(traceReferenceComputeTypeName(type)) {
        computeInternal(type, currentCoroutineContext())
      }
      if (!completed) {
        return@traceSuspendSection null
      }
    }

    ReferenceIndex(index.build(), sources, config, revision)
  }

  private fun loadBatch(flags: Int, checkCancelled: () -> Unit) = traceSection(TRACE_REFERENCE_LOAD_BATCH) {
    val packages = installedAppRepository.getInstalledPackages(flags)
    checkCancelled()
    packages.associateByTo(HashMap(packages.size)) { it.packageName }
  }

  // A single flag per batch keeps Binder payloads bounded. Callers must discard the
  // resolver before moving to the next component type.
  internal fun componentBatch(@LibType type: Int, checkCancelled: () -> Unit): (PackageInfo) -> PackageInfo? {
    val flags = requireNotNull(getPackageInfoFlags(type))
    val packages = loadBatch(flags, checkCancelled)
    return { target ->
      val app = target.applicationInfo
      val declaration = packages[target.packageName] ?: readReferencePackage(target, flags)
      val info = if (app != null && FreezeUtils.isAppFrozen(app) &&
        (!app.splitSourceDirs.isNullOrEmpty() || !declaration?.applicationInfo?.splitSourceDirs.isNullOrEmpty())
      ) {
        // The frozen-archive fallback parses only base.apk. Its split paths alone
        // cannot prove that a component is absent. Ask for Android's merged view.
        val splits = app.splitSourceDirs.orEmpty().toSet() + declaration?.applicationInfo?.splitSourceDirs.orEmpty()
        installedAppRepository.getPackageInfo(target.packageName, flags, resolveFrozenArchiveInfo = false)
          ?.takeIf { it.applicationInfo?.splitSourceDirs.orEmpty().toSet().containsAll(splits) }
      } else {
        declaration
      }
      info?.takeIf { it.sameInstalledVersion(target) }
    }
  }

  private fun getPackageInfoFlags(@LibType type: Int): Int? = when (type) {
    SERVICE -> PackageManager.GET_SERVICES
    ACTIVITY -> PackageManager.GET_ACTIVITIES
    RECEIVER -> PackageManager.GET_RECEIVERS
    PROVIDER -> PackageManager.GET_PROVIDERS
    PERMISSION -> PackageManager.GET_PERMISSIONS
    METADATA -> PackageManager.GET_META_DATA
    else -> null
  }

  // Match the batch reader: frozen APK parsing can fail even when the system
  // still exposes the requested components. Never fall back to the bare inventory row.
  private fun readReferencePackage(target: PackageInfo, flags: Int): PackageInfo? {
    val name = target.packageName
    val resolved = installedAppRepository.getPackageInfo(name, flags)
    if (resolved != null || target.applicationInfo?.let(FreezeUtils::isAppFrozen) != true) return resolved
    return installedAppRepository.getPackageInfo(name, flags, resolveFrozenArchiveInfo = false)
      ?.takeIf { it.sameInstalledVersion(target) }
  }

  private fun scanOne(
    index: ReferenceMembership.Builder,
    target: PackageInfo,
    @LibType type: Int,
    resolve: (String) -> PackageInfo?,
    checkCancelled: () -> Unit
  ) {
    if ((type == ACTION || type == NATIVE) && target.isArchivedPackage() && target.applicationInfo?.sourceDir == null) return
    val name = target.packageName
    computeComponentReference(index, name, type, { pkg ->
      resolve(pkg).also { if (it == null) index.retry(name, type) }
    }, checkCancelled)
  }

  // Full inventory reads can replace every PackageInfo without changing the
  // installations. Conversely, a replacement can reuse a cached PackageInfo.
  internal suspend fun refreshIndex(
    existing: ReferenceIndex,
    config: ReferenceConfig,
    revision: Long,
    onProgress: (Int) -> Unit
  ): ReferenceIndex {
    if (existing.revision == revision && existing.config == config && existing.complete) return existing
    val packages = if (existing.revision != revision) {
      installedAppRepository.getApplicationList().associateBy { it.packageName }
    } else {
      installedAppRepository.getApplicationMap()
    }
    val targets = packages.values.filter { pkg ->
      pkg.applicationInfo?.let { config.showSystemApps || (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 } == true
    }
    val types = getSelectedLibReferenceTypes(config.options)
    val sources = sources(targets, config)
    val index = ReferenceMembership.Builder()
    val changed = hashSetOf<String>()
    for ((name, token) in sources) {
      val current = token.get()
      if (current == null || existing.sources[name]?.get() !== current) changed.add(name)
    }
    val context = currentCoroutineContext()
    if (config.options != existing.config.options || (changed.isNotEmpty() && changed.size == targets.size)) {
      // A new inventory can replace every PackageInfo. Reuse the batched loaders in that case.
      val rebuilt = buildIndex(config, packages.values.toList(), onProgress)
      context.ensureActive()
      return checkNotNull(rebuilt)
    }
    val work = types.associateWith { type ->
      val retry = existing.membership.failures[type].orEmpty()
      targets.filter { it.packageName in changed || it.packageName in retry }
    }
    val total = work.values.sumOf { it.size }
    val progress = ReferenceProgress(total, onProgress)
    progress.start()
    for ((type, pending) in work) {
      if (pending.isEmpty()) continue
      context.ensureActive()
      val flags = getPackageInfoFlags(type)
      val largeDelta = pending.size > MAX_INDIVIDUAL_LOOKUPS_PER_TYPE || pending.size * 2 >= packages.size
      val batch = if (flags != null && pending.size > 1 && largeDelta) {
        loadBatch(flags, context::ensureActive)
      } else {
        emptyMap()
      }
      for (target in pending) {
        context.ensureActive()
        scanOne(index, target, type, { name ->
          if (flags == null) target else batch[name] ?: readReferencePackage(target, flags)
        }, context::ensureActive)
        progress.advance()
      }
    }
    context.ensureActive()
    // Include removals and packages hidden by the system-app filter.
    existing.sources.keys.filterTo(changed) { it !in sources }
    return ReferenceIndex(index.merge(existing.membership, changed, context), sources, config, revision)
  }

  suspend fun matchRules(
    index: ReferenceIndex,
    config: MatchConfig,
    onProgress: (Int) -> Unit
  ): List<LibReferenceItem>? = traceSuspendSection(TRACE_REFERENCE_MATCH_RULES) {
    index.membership.matchRules(ruleCatalog, config.threshold, config.onlyNotMarked, onProgress)
  }

  private fun getSelectedLibReferenceTypes(options: Int): List<Int> {
    return mutableListOf<Int>().apply {
      if (options and LibReferenceOptions.NATIVE_LIBS > 0) add(NATIVE)
      if (options and LibReferenceOptions.SERVICES > 0) add(SERVICE)
      if (options and LibReferenceOptions.ACTIVITIES > 0) add(ACTIVITY)
      if (options and LibReferenceOptions.RECEIVERS > 0) add(RECEIVER)
      if (options and LibReferenceOptions.PROVIDERS > 0) add(PROVIDER)
      if (options and LibReferenceOptions.PERMISSIONS > 0) add(PERMISSION)
      if (options and LibReferenceOptions.METADATA > 0) add(METADATA)
      if (options and LibReferenceOptions.PACKAGES > 0) add(PACKAGE)
      if (options and LibReferenceOptions.SHARED_UID > 0) add(SHARED_UID)
      if (options and LibReferenceOptions.ACTION > 0) add(ACTION)
    }
  }

  private fun computeComponentReference(
    index: ReferenceMembership.Builder,
    packageName: String,
    @LibType type: Int,
    getPackageInfo: (String) -> PackageInfo?,
    checkCancelled: () -> Unit
  ) {
    runCatching {
      when (type) {
        NATIVE -> {
          val packageInfo = getPackageInfo(packageName) ?: return
          val names = ruleCatalog.nativeReferences(packageInfo, checkCancelled) { index.retry(packageName, type) }
          for (name in names) index.addReference(name, packageName, NATIVE)
        }

        SERVICE -> {
          val packageInfo = getPackageInfo(packageName) ?: return
          computeComponentReferenceInternal(index, packageName, type, packageInfo.services)
        }

        ACTIVITY -> {
          val packageInfo = getPackageInfo(packageName) ?: return
          computeComponentReferenceInternal(index, packageName, type, packageInfo.activities)
        }

        RECEIVER -> {
          val packageInfo = getPackageInfo(packageName) ?: return
          computeComponentReferenceInternal(index, packageName, type, packageInfo.receivers)
        }

        PROVIDER -> {
          val packageInfo = getPackageInfo(packageName) ?: return
          computeComponentReferenceInternal(index, packageName, type, packageInfo.providers)
        }

        DEX -> {
          val packageInfo = getPackageInfo(packageName) ?: return
          val list = DexArchiveScanner.getDexList(packageInfo)
            .asSequence()
            .filter { it.name.startsWith(packageName).not() }
            .map { it.name }
          computeReferenceInternal(
            index,
            packageName,
            DEX,
            list
          )
        }

        PERMISSION -> {
          val packageInfo = getPackageInfo(packageName) ?: return
          computeReferenceInternal(
            index,
            packageName,
            PERMISSION,
            packageInfo.requestedPermissions?.asSequence()
          )
        }

        METADATA -> {
          val packageInfo = getPackageInfo(packageName) ?: return
          computeReferenceInternal(
            index,
            packageName,
            METADATA,
            packageInfo.applicationInfo?.metaData?.keySet()?.asSequence()
          )
        }

        PACKAGE -> {
          val firstDot = packageName.indexOf('.')
          val secondDot = if (firstDot >= 0) packageName.indexOf('.', firstDot + 1) else -1
          val packagePrefix = if (secondDot >= 0) packageName.substring(0, secondDot) else packageName
          index.addReference(packagePrefix, packageName, PACKAGE)
        }

        SHARED_UID -> {
          val packageInfo = getPackageInfo(packageName) ?: return
          if (packageInfo.sharedUserId?.isNotBlank() == true) {
            index.addReference(packageInfo.sharedUserId!!, packageName, SHARED_UID)
          }
        }

        ACTION -> {
          val packageInfo = getPackageInfo(packageName) ?: return
          val list = IntentFilterUtils.readComponents(packageInfo, checkCancelled) { index.retry(packageName, type) }
            .flatMap { it.actions }
          computeReferenceInternal(
            index,
            packageName,
            ACTION,
            list
          )
        }

        else -> {}
      }
    }.getOrElseRecoverable { e ->
      index.retry(packageName, type)
      Timber.e(e)
    }
  }

  private fun computeComponentReferenceInternal(
    index: ReferenceMembership.Builder,
    packageName: String,
    @LibType type: Int,
    components: Array<out ComponentInfo>?
  ) {
    computeReferenceInternal(
      index,
      packageName,
      type,
      components.orEmpty()
        .asSequence()
        .filter { it.name.startsWith(packageName).not() }
        .map { it.name }
    )
  }

  private fun computeReferenceInternal(
    index: ReferenceMembership.Builder,
    packageName: String,
    @LibType type: Int,
    list: Sequence<String>?
  ) {
    list?.forEach {
      index.addReference(it, packageName, type)
    }
  }

  data class ReferenceConfig(
    val showSystemApps: Boolean,
    val options: Int
  )

  data class MatchConfig(
    val threshold: Int,
    val onlyNotMarked: Boolean
  )

  // Weak identity tokens never retain full platform batches beyond a scan.
  private fun sources(targets: List<PackageInfo>, config: ReferenceConfig) = targets.asSequence().filter { info ->
    info.applicationInfo?.let { config.showSystemApps || (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 } == true
  }.associate { it.packageName to WeakReference(installedAppRepository.installationIdentity(it)) }

  class ReferenceIndex internal constructor(
    internal val membership: ReferenceMembership,
    internal val sources: Map<String, WeakReference<Any>> = emptyMap(),
    internal val config: ReferenceConfig = ReferenceConfig(true, 0),
    internal val revision: Long = 0
  ) {
    internal val complete get() = membership.failures.isEmpty()
    internal val rulesComplete get() = membership.rulesComplete

    internal fun snapshotReferences() = membership.snapshotReferences()

    internal fun invalidateRules() = membership.invalidateRules()

    fun clear() = membership.clear()
  }
}

// Reference counts and per-library drill-down must see the same installation,
// including companion libraries, even when a frozen package needs split recovery.
internal fun RuleCatalog.nativeReferences(
  info: PackageInfo,
  checkCancelled: () -> Unit,
  onlyName: String? = null,
  onIncomplete: () -> Unit = {}
): List<String> {
  val source = AnalysisSource.Installed(info)
  val members = if (source.trustedInstallation()) null else source.resolveApks(checkCancelled)
  if (members?.complete == false) onIncomplete()
  val names = NativeLibraryAnalyzer.readNativeDirLibs(info, checkCancelled, members?.splits, onIncomplete).map { it.name }
  if (onlyName != null && onlyName !in names) return emptyList()
  val candidates = if (onlyName == null) names else listOf(onlyName)
  val valid = checkNativeLibValidations(
    source = source,
    nativeLibs = candidates,
    otherNativeLibNames = names,
    onIncomplete = onIncomplete,
    checkCancelled = checkCancelled
  )
  if (members != null && members.files.isNotEmpty() && !members.revision.isCurrent(requireReadable = false)) {
    onIncomplete()
    return emptyList()
  }
  return candidates.filter { valid[it] == true }
}
