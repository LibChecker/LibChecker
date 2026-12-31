package com.absinthe.libchecker.domain

import android.content.pm.PackageInfo
import com.absinthe.libchecker.database.entity.LCItem
import java.io.File

internal class InvalidUiState(
  val packages: List<PackageInfo>,
  val item: LCItem,
  val file: File
)
