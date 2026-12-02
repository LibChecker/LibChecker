package com.absinthe.libchecker.domain.app.detail.model

import java.io.File

data class AppBundleDisplayData(
  val items: List<AppBundleItem>,
  val totalSizeText: String
)

data class AppBundleItem(
  val nameText: String,
  val kindText: String,
  val sizeText: String,
  val fraction: Double,
  val percentText: String,
  val contentDescription: String,
  val sourceFile: File? = null
)
