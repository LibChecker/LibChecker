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
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.domain.statistics.reference.TRACE_REFERENCE_BUILD_INDEX
import com.absinthe.libchecker.domain.statistics.reference.TRACE_REFERENCE_LOAD_BATCH
import com.absinthe.libchecker.domain.statistics.reference.TRACE_REFERENCE_MATCH_RULES
import com.absinthe.libchecker.domain.statistics.reference.model.LibReferenceItem
import com.absinthe.libchecker.domain.statistics.reference.traceReferenceComputeTypeName
import com.absinthe.libchecker.domain.statistics.reference.traceReferenceSection
import com.absinthe.libchecker.utils.IntentFilterUtils
import com.absinthe.libchecker.utils.dex.DexArchiveScanner
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.traceSuspendSection
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import timber.log.Timber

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
    val index = ReferenceIndexBuilder()
    val types = getSelectedLibReferenceTypes(config.options)
    if (targets.isEmpty() || types.isEmpty()) {
      return@traceSuspendSection index.build()
    }
    val basePackageInfoCache = HashMap<String, PackageInfo>()
    val progressTotal = (targets.size * types.size).coerceAtLeast(1)
    var progressCount = 0

    fun updateProgress(count: Int = progressCount, allowComplete: Boolean = true) {
      onProgress(toProgressPercent(count, progressTotal, allowComplete))
    }

    fun getBasePackageInfo(packageName: String): PackageInfo? {
      basePackageInfoCache[packageName]?.let { return it }
      return packageInfoByName[packageName]
        ?: installedAppRepository.getPackageInfo(packageName)
          ?.also { basePackageInfoCache[packageName] = it }
    }

    fun getPackageInfoFlags(@LibType type: Int): Int? {
      return when (type) {
        SERVICE -> PackageManager.GET_SERVICES
        ACTIVITY -> PackageManager.GET_ACTIVITIES
        RECEIVER -> PackageManager.GET_RECEIVERS
        PROVIDER -> PackageManager.GET_PROVIDERS
        PERMISSION -> PackageManager.GET_PERMISSIONS
        METADATA -> PackageManager.GET_META_DATA
        else -> null
      }
    }

    onProgress(0)

    fun createPackageInfoResolver(@LibType type: Int, checkCancelled: () -> Unit): (String) -> PackageInfo? {
      checkCancelled()
      val flags = getPackageInfoFlags(type) ?: return ::getBasePackageInfo
      val batchByPackageName = traceReferenceSection(TRACE_REFERENCE_LOAD_BATCH) {
        val packages = installedAppRepository.getInstalledPackages(flags)
        checkCancelled()
        packages.associateByTo(HashMap(packages.size)) { it.packageName }
      }
      val fallbackCache = HashMap<String, PackageInfo?>()
      return { packageName ->
        batchByPackageName[packageName] ?: if (fallbackCache.containsKey(packageName)) {
          fallbackCache[packageName]
        } else {
          installedAppRepository.getPackageInfo(packageName, flags).also {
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
          progressCount++
          updateProgress()
          continue
        }
        if (!config.showSystemApps && (applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) > 0) {
          progressCount++
          updateProgress()
          continue
        }

        computeComponentReference(index, target.packageName, type, getPackageInfo, coroutineContext::ensureActive)
        coroutineContext.ensureActive()
        progressCount++
        updateProgress()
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

  @SuppressLint("WrongConstant")
  suspend fun matchRules(
    index: ReferenceIndex,
    config: MatchConfig,
    onProgress: (Int) -> Unit
  ): List<LibReferenceItem>? = traceSuspendSection(TRACE_REFERENCE_MATCH_RULES) {
    currentCoroutineContext().ensureActive()
    val references = index.snapshotReferences()
    val refList = mutableListOf<LibReferenceItem>()
    var progressCount = 0

    fun updateProgress(count: Int = progressCount, allowComplete: Boolean = true) {
      val size = references.size
      if (size > 0) {
        onProgress(toProgressPercent(count, size, allowComplete))
      }
    }

    updateProgress()

    for (entry in references) {
      if (!currentCoroutineContext().isActive) {
        return@traceSuspendSection null
      }

      val libName = entry.name
      val referredList = entry.packageNames
      val type = entry.type
      if (referredList.size >= config.threshold && libName.isNotBlank()) {
        val item = entry.matched ?: LibReferenceItem(
          libName,
          ruleCatalog.getReferenceRule(libName, type),
          referredList,
          type
        ).also { entry.matched = it }
        if (!config.onlyNotMarked || item.rule == null) {
          refList.add(item)
        }
      }

      progressCount++
      updateProgress()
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

  private fun toProgressPercent(count: Int, total: Int, allowComplete: Boolean): Int {
    if (count <= 0) {
      return 0
    }
    if (count >= total) {
      return if (allowComplete) 100 else 99
    }
    return (((count * 100) + total - 1) / total).coerceAtMost(99)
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
          val list = NativeLibraryAnalyzer.getNativeDirLibs(packageInfo, checkCancelled = checkCancelled)
          val nativeLibNames = list.map { it.name }
          val validationResults = ruleCatalog.checkNativeLibValidations(
            source = AnalysisSource.Installed(packageInfo),
            checkCancelled = checkCancelled,
            nativeLibs = nativeLibNames,
            otherNativeLibNames = nativeLibNames
          )
          val mapped =
            list.asSequence()
              .filter { validationResults[it.name] == true }
              .map { it.name }
          computeReferenceInternal(
            index,
            packageName,
            NATIVE,
            mapped
          )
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
          val list = IntentFilterUtils.readComponents(packageInfo, checkCancelled, index::markIncomplete)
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

  internal class ReferenceIndexBuilder {
    private data class ReferenceKey(@LibType val type: Int, val name: String)

    private val references = HashMap<ReferenceKey, MutableSet<String>>()
    private var complete = true

    fun markIncomplete() {
      complete = false
    }

    fun addReference(reference: String, packageName: String, @LibType type: Int) {
      references.getOrPut(ReferenceKey(type, reference)) { HashSet() }.add(packageName)
    }

    fun build() = ReferenceIndex(
      references.map { (key, packages) ->
        ReferenceEntry(key.name, if (packages.size == 1) setOf(packages.first()) else packages, key.type)
      },
      complete
    )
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

  class ReferenceIndex internal constructor(private var entries: List<ReferenceEntry>, internal val complete: Boolean) {
    internal fun snapshotReferences() = entries

    internal fun invalidateRules() {
      entries.forEach { it.matched = null }
    }

    fun clear() {
      entries = emptyList()
    }
  }
}
