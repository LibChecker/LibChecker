package com.absinthe.libchecker.domain.statistics.reference.usecase

import android.annotation.SuppressLint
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
import com.absinthe.libchecker.domain.rules.BatchRuleCatalog
import com.absinthe.libchecker.domain.rules.ReferenceRuleQuery
import com.absinthe.libchecker.domain.rules.ReferenceRuleResult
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
private const val REFERENCE_RULE_BATCH_SIZE = 256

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
    val index = ReferenceIndexBuilder(targets, config, applicationRevision.value, identity = installedAppRepository::installationIdentity)
    val types = getSelectedLibReferenceTypes(config.options)
    if (targets.isEmpty() || types.isEmpty()) {
      return@traceSuspendSection index.build()
    }
    val basePackageInfoCache = HashMap<String, PackageInfo>()
    val progress = Progress(targets.size * types.size, onProgress)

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

    index.build()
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
    index: ReferenceIndexBuilder,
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
    val index = ReferenceIndexBuilder(targets, config, revision, identity = installedAppRepository::installationIdentity)
    val changed = hashSetOf<String>()
    for ((name, token) in index.sources) {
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
      val retry = existing.failures[type].orEmpty()
      targets.filter { it.packageName in changed || it.packageName in retry }
    }
    val total = work.values.sumOf { it.size }
    val progress = Progress(total, onProgress)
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
    existing.sources.keys.filterTo(changed) { it !in index.sources }
    return index.merge(existing, changed, context)
  }

  @SuppressLint("WrongConstant")
  suspend fun matchRules(
    index: ReferenceIndex,
    config: MatchConfig,
    onProgress: (Int) -> Unit
  ): List<LibReferenceItem>? = traceSuspendSection(TRACE_REFERENCE_MATCH_RULES) {
    currentCoroutineContext().ensureActive()
    val references = index.snapshotReferences()
    val refList = mutableListOf<LibReferenceItem>()
    index.rulesComplete = true
    val progress = Progress(references.size, onProgress)
    progress.start()

    var batchStart = 0
    while (batchStart < references.size) {
      if (!currentCoroutineContext().isActive) {
        return@traceSuspendSection null
      }
      val batchEnd = minOf(batchStart + REFERENCE_RULE_BATCH_SIZE, references.size)
      var pending: ArrayList<ReferenceEntry>? = null
      for (offset in batchStart until batchEnd) {
        val entry = references[offset]
        if (entry.matched == null && entry.packageNames.size >= config.threshold && entry.name.isNotBlank()) {
          (pending ?: ArrayList<ReferenceEntry>().also { pending = it }).add(entry)
        }
      }
      val pendingEntries = pending ?: emptyList()
      val resolved = if (pendingEntries.isEmpty()) {
        emptyList()
      } else if (ruleCatalog is BatchRuleCatalog) {
        ruleCatalog.getReferenceRules(pendingEntries.map { ReferenceRuleQuery(it.name, it.type) })
      } else {
        pendingEntries.map { entry ->
          var complete = true
          val rule = ruleCatalog.getReferenceRule(entry.name, entry.type) { complete = false }
          ReferenceRuleResult(rule, complete)
        }
      }
      check(resolved.size == pendingEntries.size) { "Incomplete reference rule batch" }
      var resolvedIndex = 0
      for (offset in batchStart until batchEnd) {
        val entry = references[offset]
        val libName = entry.name
        val referredList = entry.packageNames
        val type = entry.type
        if (referredList.size >= config.threshold && libName.isNotBlank()) {
          val item = entry.matched ?: run {
            val result = resolved[resolvedIndex++]
            val next = LibReferenceItem(libName, result.rule, referredList, type)
            if (result.complete) entry.matched = next else index.rulesComplete = false
            next
          }
          if (!config.onlyNotMarked || item.rule == null) {
            refList.add(item)
          }
        }
        progress.advance()
      }
      batchStart = batchEnd
    }

    refList.sortWith(compareByDescending<LibReferenceItem> { it.referredList.size }.thenBy { it.type }.thenBy { it.libName })
    refList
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

  private class Progress(private val total: Int, private val publish: (Int) -> Unit) {
    private var completed = 0
    private var last = 0

    fun start() {
      if (total > 0) publish(0)
    }

    fun advance() {
      completed++
      val percent = if (completed == total) 100 else ((completed * 100L + total - 1) / total).toInt().coerceAtMost(99)
      if (percent != last) {
        last = percent
        publish(percent)
      }
    }
  }

  private fun computeComponentReference(
    index: ReferenceIndexBuilder,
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
    index: ReferenceIndexBuilder,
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
    index: ReferenceIndexBuilder,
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

  internal class ReferenceIndexBuilder(
    targets: List<PackageInfo> = emptyList(),
    private val config: ReferenceConfig = ReferenceConfig(true, 0),
    private val revision: Long = 0,
    identity: (PackageInfo) -> Any = { it }
  ) {
    private val references = HashMap<Int, HashMap<String, ArrayList<String>>>()
    private val failures = mutableMapOf<Int, MutableSet<String>>()

    // Weak identity tokens never retain full platform batches beyond a scan.
    val sources = targets.asSequence().filter { info ->
      info.applicationInfo?.let { config.showSystemApps || (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 } == true
    }.associate { it.packageName to WeakReference(identity(it)) }

    fun retry(name: String, type: Int) {
      failures.getOrPut(type) { hashSetOf() }.add(name)
    }

    fun addReference(reference: String, packageName: String, @LibType type: Int) {
      val byName = references.getOrPut(type) { HashMap() }
      byName.getOrPut(reference) { ArrayList() }.add(packageName)
    }

    fun build(): ReferenceIndex = finish(ArrayList(references.values.sumOf { it.size }))

    // Keep the delta local to this refresh. No reverse map or previous index is
    // retained once the new list of entry references has been published.
    fun merge(previous: ReferenceIndex, replaced: Set<String>, context: CoroutineContext): ReferenceIndex {
      val old = previous.snapshotReferences()
      val entries = ArrayList<ReferenceEntry>(old.size)
      val changes = HashMap<Int, MembershipChanges>()
      for (entry in old) {
        context.ensureActive()
        val delta = changes.getOrPut(entry.type) {
          val retry = previous.failures[entry.type]
          MembershipChanges(if (retry == null) replaced else replaced + retry, references[entry.type])
        }
        delta.applyTo(entry)?.let(entries::add)
      }
      return finish(entries).also { context.ensureActive() }
    }

    private class MembershipChanges(
      private val replaced: Set<String>,
      private val incoming: MutableMap<String, ArrayList<String>>?
    ) {
      private val single = replaced.singleOrNull()

      fun applyTo(entry: ReferenceEntry): ReferenceEntry? {
        if (replaced.isEmpty()) return entry
        val additions = incoming?.remove(entry.name)
        val members = entry.packageNames
        if (single != null) {
          // A replacement often reports exactly the same references as before.
          if ((single in members) == (additions != null)) return entry
        } else if (additions == null && members.none { it in replaced }) {
          return entry
        }

        val updated = ArrayList<String>(members.size + additions.orEmpty().size)
        for (member in members) if (member !in replaced) updated.add(member)
        updated.addAll(additions.orEmpty())
        val packages = compactPackageNames(updated) ?: return null
        if (packages == members) return entry
        return ReferenceEntry(entry.name, packages, entry.type).also {
          // Rules are keyed by type and name. Catalog invalidation still clears
          // every match, including a cached miss, before the next match pass.
          it.matched = entry.matched?.copy(referredList = packages)
        }
      }
    }

    private fun finish(entries: ArrayList<ReferenceEntry>): ReferenceIndex {
      for ((type, byName) in references) {
        for ((name, packageNames) in byName) {
          compactPackageNames(packageNames)?.let { entries.add(ReferenceEntry(name, it, type)) }
        }
      }
      return ReferenceIndex(entries, sources, failures, config, revision)
    }
  }

  // Each index belongs to one serialized computation session. A matched item also
  // records a successful lookup with no rule, so toggling filters needs no lookup.
  internal class ReferenceEntry(
    val name: String,
    val packageNames: Set<String>,
    @LibType val type: Int
  ) {
    var matched: LibReferenceItem? = null
  }

  class ReferenceIndex internal constructor(
    private var entries: List<ReferenceEntry>,
    internal val sources: Map<String, WeakReference<Any>>,
    internal val failures: Map<Int, Set<String>>,
    internal val config: ReferenceConfig,
    internal val revision: Long
  ) {
    internal val complete get() = failures.isEmpty()

    // A failed rule lookup needs another match pass, not another package scan.
    internal var rulesComplete = true

    internal fun snapshotReferences() = entries

    internal fun invalidateRules() {
      entries.forEach { it.matched = null }
    }

    fun clear() {
      entries = emptyList()
    }
  }
}

// Sorted membership preserves the previous TreeSet iteration order and the
// first-four preview. Immutable arrays avoid one tree node per package reference.
private class SortedPackageSet(private val names: Array<String>) : AbstractSet<String>() {
  override val size: Int get() = names.size

  override fun contains(element: String): Boolean = names.binarySearch(element) >= 0

  override fun iterator(): Iterator<String> = names.iterator()

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other is SortedPackageSet) return names.contentEquals(other.names)
    return other is Set<*> && other.size == size && other.containsAll(this)
  }

  override fun hashCode(): Int = names.contentHashCode()
}

private fun compactPackageNames(names: Collection<String>): Set<String>? {
  if (names.isEmpty()) return null
  val sorted = ArrayList(names).toTypedArray()
  sorted.sort()
  var unique = 1
  for (index in 1 until sorted.size) {
    if (sorted[index] != sorted[unique - 1]) sorted[unique++] = sorted[index]
  }
  if (unique == 1) return setOf(sorted[0])
  return SortedPackageSet(if (unique == sorted.size) sorted else sorted.copyOf(unique))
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
