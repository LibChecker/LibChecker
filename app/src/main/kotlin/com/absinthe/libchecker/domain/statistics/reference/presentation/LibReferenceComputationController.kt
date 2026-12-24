package com.absinthe.libchecker.domain.statistics.reference.presentation

import android.content.pm.PackageInfo
import com.absinthe.libchecker.annotation.PERMISSION
import com.absinthe.libchecker.domain.app.repository.PackageListLoadException
import com.absinthe.libchecker.domain.statistics.reference.TRACE_REFERENCE_MAP_RESULT
import com.absinthe.libchecker.domain.statistics.reference.TRACE_REFERENCE_SUBMIT_RESULT
import com.absinthe.libchecker.domain.statistics.reference.model.LibReference
import com.absinthe.libchecker.domain.statistics.reference.model.LibReferenceItem
import com.absinthe.libchecker.domain.statistics.reference.model.LibReferenceLoadingState
import com.absinthe.libchecker.domain.statistics.reference.repository.PermissionLabelResolver
import com.absinthe.libchecker.domain.statistics.reference.usecase.ComputeLibReferenceUseCase
import com.absinthe.libchecker.domain.statistics.reference.usecase.GetLibReferenceConfigUseCase
import com.absinthe.libchecker.domain.statistics.reference.usecase.GetLibReferenceIconPackagesUseCase
import com.absinthe.libchecker.utils.traceSuspendSection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

class LibReferenceComputationController(
  private val scope: CoroutineScope,
  private val computeLibReferenceUseCase: ComputeLibReferenceUseCase,
  private val getLibReferenceIconPackagesUseCase: GetLibReferenceIconPackagesUseCase,
  private val getLibReferenceConfigUseCase: GetLibReferenceConfigUseCase,
  private val permissionLabelResolver: PermissionLabelResolver,
  private val updateLoadingState: (LibReferenceLoadingState) -> Unit
) {
  // Even identical rows complete a new request and must dismiss its loading state.
  class Result(val rows: List<LibReference>, val config: ComputeLibReferenceUseCase.MatchConfig)

  private val _libReference = MutableStateFlow<Result?>(null)
  val libReference = _libReference.asStateFlow()

  val applicationRevision = computeLibReferenceUseCase.applicationRevision
  private var scanRevision: Long? = null

  fun refreshChangedApplications() = synchronized(requestLock) {
    if (scanRevision != null && scanRevision != applicationRevision.value) match()
  }

  private val requestLock = Any()
  private val computationMutex = Mutex()
  private var generation = 0L
  private var computationJob: Job? = null
  private var scanConfig: ComputeLibReferenceUseCase.ReferenceConfig? = null
  private var cachedIndex: ComputeLibReferenceUseCase.ReferenceIndex? = null
  private var rulesDirty = false

  internal var temporaryOptions: Int? = null

  fun compute() = start(forceScan = true)

  fun match() = start(forceScan = false)

  fun releaseIndex() = synchronized(requestLock) {
    scanConfig = null
    cachedIndex = null
  }

  fun invalidateRules() = synchronized(requestLock) {
    rulesDirty = true
    match()
  }

  private fun start(forceScan: Boolean) = synchronized(requestLock) {
    val configured = getLibReferenceConfigUseCase.getReferenceConfig()
    val referenceConfig = temporaryOptions?.let { configured.copy(options = it) } ?: configured
    val revision = applicationRevision.value
    if (forceScan || scanConfig != referenceConfig || scanRevision != revision) {
      if (forceScan || scanConfig?.options != referenceConfig.options) cachedIndex = null
      scanRevision = revision
      scanConfig = referenceConfig
    } else if (cachedIndex == null && computationJob?.isActive == true) {
      // The ongoing scan reads the latest matching settings after publishing its index.
      return@synchronized
    }
    computationJob?.cancel()
    val request = ++generation
    val retained = cachedIndex
    val previous = _libReference.value.takeIf {
      retained != null && retained.complete && retained.rulesComplete &&
        retained.revision == revision && retained.config == referenceConfig && !rulesDirty
    }
    updateLoadingState(LibReferenceLoadingState.Preparing)
    _libReference.value = null
    computationJob = scope.launch(Dispatchers.IO) {
      computationMutex.withLock {
        currentCoroutineContext().ensureActive()
        try {
          val progress: (Int) -> Unit = { percent ->
            publish(request) { updateLoadingState(LibReferenceLoadingState.Scanning(percent)) }
          }
          val index = if (retained == null) {
            computeLibReferenceUseCase.buildIndex(referenceConfig, progress) ?: return@withLock
          } else {
            computeLibReferenceUseCase.refreshIndex(retained, referenceConfig, revision, progress)
          }
          val invalidate = synchronized(requestLock) {
            if (generation != request || scanRevision != applicationRevision.value) return@withLock
            if (scanConfig != null) cachedIndex = index
            rulesDirty.also { rulesDirty = false }
          }
          if (invalidate) index.invalidateRules()
          val config = getLibReferenceConfigUseCase.getMatchConfig()
          if (previous != null && previous.config.onlyNotMarked == config.onlyNotMarked &&
            previous.config.threshold <= config.threshold
          ) {
            val rows = previous.rows.filter { it.referredList.size >= config.threshold }
            publish(request) { _libReference.value = Result(rows, config) }
            return@withLock
          }
          currentCoroutineContext().ensureActive()
          publish(request) { updateLoadingState(LibReferenceLoadingState.Matching()) }
          val items = computeLibReferenceUseCase.matchRules(
            index,
            config,
            onProgress = { progress ->
              publish(request) { updateLoadingState(LibReferenceLoadingState.Matching(progress)) }
            }
          ) ?: return@withLock
          currentCoroutineContext().ensureActive()
          publish(request) { updateLoadingState(LibReferenceLoadingState.Organizing()) }
          val refList = traceSuspendSection(TRACE_REFERENCE_MAP_RESULT) {
            val packages = getLibReferenceIconPackagesUseCase.currentPackages()
            var lastProgress = 0
            items.mapIndexed { position, item ->
              currentCoroutineContext().ensureActive()
              val reference = item.toLibReference(packages)
              currentCoroutineContext().ensureActive()
              val progress = ((position + 1).toLong() * 100 / items.size).toInt()
              if (progress != lastProgress) {
                lastProgress = progress
                publish(request) { updateLoadingState(LibReferenceLoadingState.Organizing(progress)) }
              }
              reference
            }
          }
          currentCoroutineContext().ensureActive()
          traceSuspendSection(TRACE_REFERENCE_SUBMIT_RESULT) {
            publish(request) { _libReference.value = Result(refList, config) }
          }
        } catch (e: PackageListLoadException) {
          Timber.w(e)
          publish(request) { updateLoadingState(LibReferenceLoadingState.Failed) }
        }
      }
    }
  }

  private inline fun publish(request: Long, block: () -> Unit) {
    synchronized(requestLock) {
      if (request == generation && scanRevision == applicationRevision.value) {
        block()
      }
    }
  }

  private fun LibReferenceItem.toLibReference(packageInfoByName: Map<String, PackageInfo>): LibReference {
    return LibReference(
      libName,
      rule,
      referredList,
      type,
      iconPackages = getLibReferenceIconPackagesUseCase(referredList, packageInfoByName),
      resolvedLabel = if (type == PERMISSION) permissionLabelResolver.resolve(libName) else null
    )
  }

  class Factory(
    private val computeLibReferenceUseCase: ComputeLibReferenceUseCase,
    private val getLibReferenceIconPackagesUseCase: GetLibReferenceIconPackagesUseCase,
    private val getLibReferenceConfigUseCase: GetLibReferenceConfigUseCase,
    private val permissionLabelResolver: PermissionLabelResolver
  ) {
    fun create(
      scope: CoroutineScope,
      updateLoadingState: (LibReferenceLoadingState) -> Unit
    ): LibReferenceComputationController {
      return LibReferenceComputationController(
        scope = scope,
        computeLibReferenceUseCase = computeLibReferenceUseCase,
        getLibReferenceIconPackagesUseCase = getLibReferenceIconPackagesUseCase,
        getLibReferenceConfigUseCase = getLibReferenceConfigUseCase,
        permissionLabelResolver = permissionLabelResolver,
        updateLoadingState = updateLoadingState
      )
    }
  }
}
