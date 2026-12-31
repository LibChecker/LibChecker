package com.absinthe.libchecker.domain.app.detail.presentation

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive

/** The owner may transfer an archive to a bundle parent. Each reader has a separate lease. */
interface DetailArchive : AutoCloseable {
  fun retain(): AutoCloseable
}

/** One target lifetime. A cancelled blocking reader may outlive the visible page. */
open class DetailAnalysisSession<A : DetailArchive>(
  parent: CoroutineScope,
  val id: Long,
  val target: DetailAnalysisTarget?
) : AutoCloseable {
  private val lifetime = SupervisorJob(parent.coroutineContext[Job])
  val scope = CoroutineScope(parent.coroutineContext + lifetime)
  var refreshRequired = false
  var archive: A? = null
    private set

  fun canAttach(next: DetailAnalysisTarget): Boolean = lifetime.isActive && !refreshRequired && next == target

  fun ownArchive(file: A?) {
    check(archive == null)
    archive = file
    // A bundle parent can take ownership while cancelled session readers still use the file.
    file?.retain()?.let { releaseWhenFinished(it::close) }
  }

  // A view-owned reader can finish after its target closes. Keep the file alive
  // through blocking IO and reject the result once the owning session has ended.
  suspend fun <T> read(block: suspend () -> T): T {
    lifetime.ensureActive()
    try {
      return archive?.retain().use { block() }
    } finally {
      lifetime.ensureActive()
    }
  }

  fun detachArchive(): A? = archive.also { archive = null }

  fun releaseWhenFinished(release: () -> Unit) {
    lifetime.invokeOnCompletion { release() }
  }

  override fun close() {
    lifetime.cancel()
    detachArchive()?.close()
  }
}
