package com.absinthe.libchecker.domain.app.detail.presentation

import com.absinthe.libchecker.domain.app.packageinfo.releaseApkAnalysisCache
import com.absinthe.libchecker.domain.app.packageinfo.retainApkAnalysisCache
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive

/** One target lifetime. A cancelled blocking reader may outlive the visible page. */
internal class DetailAnalysisSession(
  parent: CoroutineScope,
  val id: Long,
  val target: DetailAnalysisTarget?,
  archiveDisplayName: String? = null
) {
  private val lifetime = SupervisorJob(parent.coroutineContext[Job])
  val scope = CoroutineScope(parent.coroutineContext + lifetime)
  val packageState = DetailPackageState(target, archiveDisplayName)
  var refreshRequired = false
  var archiveFile: File? = null
    private set
  val featureState = DetailFeatureState()
  var rendered = false
  var features: Job? = null
  var abi: Job? = null
  var installSource: Job? = null
  var elf: Job? = null
  var statistics: Job? = null

  fun ownArchive(file: File?) {
    check(archiveFile == null)
    archiveFile = file
    // A bundle parent can take ownership while cancelled session readers still use the file.
    file?.retainApkAnalysisCache()?.let { releaseWhenFinished(it::close) }
  }

  // A view-owned reader can finish after its target closes. Keep the file alive
  // through blocking IO and reject the result once the owning session has ended.
  suspend fun <T> read(block: suspend () -> T): T {
    lifetime.ensureActive()
    try {
      return archiveFile?.retainApkAnalysisCache().use { block() }
    } finally {
      lifetime.ensureActive()
    }
  }

  fun detachArchive(): File? = archiveFile.also { archiveFile = null }

  fun releaseWhenFinished(release: () -> Unit) {
    lifetime.invokeOnCompletion { release() }
  }

  fun close() {
    lifetime.cancel()
    detachArchive()?.releaseApkAnalysisCache()
  }
}
