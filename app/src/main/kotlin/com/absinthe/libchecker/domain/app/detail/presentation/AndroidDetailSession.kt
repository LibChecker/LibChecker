package com.absinthe.libchecker.domain.app.detail.presentation

import com.absinthe.libchecker.domain.app.packageinfo.releaseApkAnalysisCache
import com.absinthe.libchecker.domain.app.packageinfo.retainApkAnalysisCache
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

internal class AndroidArchive(val file: File) : DetailArchive {
  override fun retain() = file.retainApkAnalysisCache()
  override fun close() = file.releaseApkAnalysisCache()
}

internal class AndroidDetailSession(
  parent: CoroutineScope,
  id: Long,
  target: DetailAnalysisTarget?,
  archiveDisplayName: String? = null
) : DetailAnalysisSession<AndroidArchive>(parent, id, target) {
  val packageState = DetailPackageState(target, archiveDisplayName)
  val featureState = DetailFeatureState()
  var rendered = false
  var features: Job? = null
  var abi: Job? = null
  var installSource: Job? = null
  var elf: Job? = null
  var statistics: Job? = null
}
