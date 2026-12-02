package com.absinthe.libchecker.domain.app.detail.model

import android.graphics.Typeface
import com.absinthe.libchecker.utils.apk.font.BundledFontEntry
import com.absinthe.libchecker.utils.apk.font.FontFaceMetadata

internal data class BundledFontPreview(val metadata: FontFaceMetadata?, val typeface: Typeface?)

internal interface BundledFontPreviewSession {
  suspend fun load(entry: BundledFontEntry): BundledFontPreview
  suspend fun close()
}
