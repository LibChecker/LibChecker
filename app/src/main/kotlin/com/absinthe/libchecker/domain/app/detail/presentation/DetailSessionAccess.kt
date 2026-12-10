package com.absinthe.libchecker.domain.app.detail.presentation

import android.content.pm.PackageInfo
import java.io.Closeable
import kotlinx.coroutines.flow.StateFlow

interface DetailSessionAccess {
  val packageInfoStateFlow: StateFlow<PackageInfo?>
  val analysisId: Long
  fun retainArchiveForReader(): Closeable?
}
