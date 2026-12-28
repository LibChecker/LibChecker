package com.absinthe.libchecker.utils.apk

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals

class APKSParserTest {

  @Test
  fun `manifest split name is stable across archive entry renames`() {
    val oldNames = resolveApksSplitNames(listOf(File("split_feature.apk"))) { "feature" }
    val newNames = resolveApksSplitNames(listOf(File("split_feature_v2.apk"))) { "feature" }

    assertContentEquals(oldNames, newNames)
  }
}
