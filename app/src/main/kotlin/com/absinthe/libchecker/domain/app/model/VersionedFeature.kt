package com.absinthe.libchecker.domain.app.model

import com.absinthe.libchecker.utils.apk.font.BundledFontEntry

data class VersionedFeature(
  val featureType: Int,
  val version: String? = null,
  val extras: Map<String, String?>? = null,
  val appFunctions: List<AppFunctionInfo> = emptyList(),
  val bundledFonts: List<BundledFontEntry> = emptyList()
)
