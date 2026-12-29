package com.absinthe.libchecker.domain.app.buildmetadata

import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.utils.dex.StoredDexQuery
import com.absinthe.libchecker.utils.dex.visitBufferedDexFiles
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import io.github.libchecker.kapk.DexView

internal const val KOTLIN_METADATA_ANNOTATION = "Lkotlin/Metadata;"
internal const val R8_MARKER_PREFIX = "~~R8{"

internal fun visitBuildMetadataDexFiles(
  zip: IZipFile,
  checkCancelled: () -> Unit,
  onReadFailure: () -> Unit,
  stringQuery: StoredDexQuery? = null,
  visit: suspend (DexView) -> Unit
): Boolean {
  var complete = true
  runCatching {
    zip.visitBufferedDexFiles(
      checkCancelled = checkCancelled,
      exhaustive = true,
      skipMissing = true,
      stringQuery = stringQuery,
      onFailure = { _, _ ->
        complete = false
        onReadFailure()
      }
    ) { dex, _, _ -> visit(dex) }
  }.getOrElseRecoverable {
    complete = false
    onReadFailure()
  }
  return complete
}
