package com.absinthe.libchecker.domain.app.detail.packageinfo

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import com.absinthe.libchecker.domain.app.detail.content.AppBundleSplitKind
import com.absinthe.libchecker.domain.app.detail.content.splitKind
import java.io.File
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GetAppDetailPackageSizeUseCaseTest {

  @get:Rule val folder = TemporaryFolder()

  @Test
  fun headerAndBreakdownCountEachFileOnceAndSortByMeasuredBytes() = runBlocking {
    val base = folder.newFile("Maps.apk").apply { writeBytes(ByteArray(20)) }
    val native = folder.newFile("split_config.arm64_v8a.apk").apply { writeBytes(ByteArray(60)) }
    val english = folder.newFile("split_config.en.apk").apply { writeBytes(ByteArray(20)) }
    val pi = PackageInfo().apply {
      applicationInfo = ApplicationInfo().apply {
        enabled = true
        sourceDir = base.path
        splitSourceDirs = arrayOf(english.path, base.path, native.path, english.path)
      }
    }

    val useCase = GetAppDetailPackageSizeUseCase()
    val installed = useCase(pi, apkPreviewInfo = null, isApkPreview = false)
    assertTrue(installed.hasSplits)
    assertEquals(100L, installed.totalSize)
    assertEquals(listOf(native.name, base.name, english.name), installed.files.map { it.name })
    assertEquals(listOf(native, base, english), installed.files.map { it.sourceFile })
    assertEquals(listOf(0.6, 0.2, 0.2), installed.files.map(installed::fractionOfTotal))
    assertEquals(AppBundleSplitKind.Base, installed.files[1].splitKind())

    val preview = useCase(pi, apkPreviewInfo = null, isApkPreview = true)
    assertFalse(preview.hasSplits)
    assertEquals(20L, preview.totalSize)
    assertEquals(base.name, preview.files.single().name)
    assertNull(preview.files.single().sourceFile)
  }

  @Test
  fun emptyPackageHasAnEmptyBaseWithFinitePercentage() = runBlocking {
    val size = GetAppDetailPackageSizeUseCase()(PackageInfo(), apkPreviewInfo = null, isApkPreview = false)
    assertFalse(size.hasSplits)
    assertEquals(0L, size.totalSize)
    assertNull(size.files.single().sourceFile)
    assertEquals(0.0, size.fractionOfTotal(size.files.single()), 0.0)
  }

  @Test
  fun sameNamedFilesKeepTheirOwnSourceAndMissingFilesCannotBeOpened() = runBlocking {
    val firstDir = folder.newFolder("first")
    val secondDir = folder.newFolder("second")
    val base = File(firstDir, "base.apk").apply { writeBytes(ByteArray(2)) }
    val first = File(firstDir, "split_config.en.apk").apply { writeBytes(ByteArray(8)) }
    val second = File(secondDir, first.name).apply { writeBytes(ByteArray(4)) }
    val missing = File(secondDir, "split_config.zh.apk")
    val pi = PackageInfo().apply {
      applicationInfo = ApplicationInfo().apply {
        enabled = true
        sourceDir = base.path
        splitSourceDirs = arrayOf(second.path, first.path, missing.path)
      }
    }

    val rows = GetAppDetailPackageSizeUseCase()(pi, apkPreviewInfo = null, isApkPreview = false).files
    assertEquals(listOf(first, second, base, null), rows.map { it.sourceFile })
  }

  @Test
  fun disabledArchiveUsesOnlyTheDeclaredFilesEvenWhenTheSplitNameIsNotPrefixed() = runBlocking {
    val base = folder.newFile("example.apk").apply { writeBytes(ByteArray(20)) }
    val feature = folder.newFile("feature.apk").apply { writeBytes(ByteArray(60)) }
    folder.newFile("split_unrelated.apk")
    val app = ApplicationInfo().apply {
      enabled = false
      sourceDir = base.path
      splitSourceDirs = arrayOf(feature.path)
    }
    val pi = PackageInfo().apply { applicationInfo = app }
    val useCase = GetAppDetailPackageSizeUseCase()
    val size = useCase(pi, apkPreviewInfo = null, isApkPreview = false, isApk = true)
    assertTrue(size.hasSplits)
    assertEquals(80L, size.totalSize)
    assertEquals(listOf(feature, base), size.files.map { it.sourceFile })

    app.splitSourceDirs = null
    val standalone = useCase(pi, apkPreviewInfo = null, isApkPreview = false, isApk = true)
    assertFalse(standalone.hasSplits)
    assertEquals(20L, standalone.totalSize)
  }

  @Test
  fun frozenPackageResolvesEachSplitFromItsInstallDirectory() = runBlocking {
    val base = folder.newFile("base.apk").apply { writeBytes(byteArrayOf(1)) }
    val split = folder.newFile("split_config.arm64_v8a.apk").apply { writeBytes(byteArrayOf(1, 2)) }
    folder.newFile("unrelated.apk")
    val pi = PackageInfo().apply {
      applicationInfo = ApplicationInfo().apply {
        enabled = false
        sourceDir = base.path
        splitSourceDirs = null
      }
    }

    val rows = GetAppDetailPackageSizeUseCase()(pi, apkPreviewInfo = null, isApkPreview = false).files
    assertEquals(listOf(split, base), rows.map { it.sourceFile })
  }

  @Test
  fun classifiesExactAndroidQualifiersAndPreservesUnknownModules() {
    val cases = mapOf(
      "split_config.arm64_v8a.apk" to AppBundleSplitKind.NativeLibs,
      "split_maps.config.x86_64.apk" to AppBundleSplitKind.NativeLibs,
      "split_config.xxhdpi.apk" to AppBundleSplitKind.Density,
      "split_config.420dpi.apk" to AppBundleSplitKind.Density,
      "split_config.en.apk" to AppBundleSplitKind.Language(Locale.ENGLISH),
      "split_config.en-rGB.apk" to AppBundleSplitKind.Language(Locale.UK),
      "split_config.b+zh+Hant+TW.apk" to AppBundleSplitKind.Language(Locale.forLanguageTag("zh-Hant-TW")),
      "split_feature.config.pt_BR.apk" to AppBundleSplitKind.Language(Locale.forLanguageTag("pt-BR")),
      "split_config.arm64_v8a_extra.apk" to AppBundleSplitKind.Other,
      "split_config.unknown.apk" to AppBundleSplitKind.Other,
      "split_en.apk" to AppBundleSplitKind.Other
    )
    cases.forEach { (name, kind) ->
      assertEquals(name, kind, AppDetailPackageFile(name, 1).splitKind())
    }
  }
}
