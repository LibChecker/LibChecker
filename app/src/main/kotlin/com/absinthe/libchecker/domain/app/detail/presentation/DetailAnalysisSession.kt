package com.absinthe.libchecker.domain.app.detail.presentation

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob

/** One target lifetime. A cancelled blocking reader may outlive the visible page. */
internal class DetailAnalysisSession(
  parent: CoroutineScope,
  val id: Long,
  val target: DetailAnalysisTarget?
) {
  private val lifetime = SupervisorJob(parent.coroutineContext[Job])
  val scope = CoroutineScope(parent.coroutineContext + lifetime)
  val featureState = DetailFeatureState()
  var rendered = false
  var features: Job? = null
  var abi: Job? = null
  var installSource: Job? = null
  var elf: Job? = null
  var statistics: Job? = null

  fun releaseWhenFinished(release: () -> Unit) {
    lifetime.invokeOnCompletion { release() }
  }

  fun close() {
    lifetime.cancel()
  }
}
