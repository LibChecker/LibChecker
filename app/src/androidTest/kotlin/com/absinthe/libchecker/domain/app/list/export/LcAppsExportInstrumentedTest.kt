package com.absinthe.libchecker.domain.app.list.export

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.domain.app.detail.feature.GetAppDetailFeaturesUseCase
import com.absinthe.libchecker.domain.app.feature.Features
import com.absinthe.libchecker.domain.app.feature.PackageFeatureDetector.scanFeatures
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.settings.model.ExportAppsDialogState
import com.absinthe.libchecker.domain.settings.presentation.ExportAppsViewModel
import com.absinthe.libchecker.domain.statistics.chart.repository.KotlinVersionRepository
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

class LcAppsExportInstrumentedTest {
  @Test
  fun exportedEvidenceMatchesListDetailAndStatistics() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val name = InstrumentationRegistry.getArguments().getString("exportPackage") ?: context.packageName
    val koin = GlobalContext.get()
    val source = koin.get<ExportPackageSource>()
    val base = source.query(name, PackageManager.GET_META_DATA)
    val installed = koin.get<InstalledAppRepository>()
    val single = object : InstalledAppRepository by installed {
      override fun getApplicationList(forceUpdate: Boolean) = listOf(base)
    }
    val output = ByteArrayOutputStream()
    LcAppsExporter.export(context, source, koin.get(), single, koin.get(), output) {}
    val features = java.util.zip.ZipInputStream(output.toByteArray().inputStream()).use { zip ->
      while (requireNotNull(zip.nextEntry).name != "apps.json") zip.closeEntry()
      org.json.JSONArray(zip.readBytes().decodeToString()).getJSONObject(0).getJSONObject("apkInfo").getJSONObject("buildFeatures")
    }
    val flags = base.scanFeatures().flags
    val detail = koin.get<GetAppDetailFeaturesUseCase>()(base, cachedFeatures = flags, isApk = false)
      .features.associateBy { it.featureType }
    val kotlin = detail[Features.KOTLIN_USED]
    if (name == context.packageName) assertTrue("Expected Kotlin in LibChecker", kotlin != null)
    val compose = detail[Features.JETPACK_COMPOSE]
    fun version(key: String) = if (features.has(key)) features.getString(key) else null
    assertEquals(flags and Features.KOTLIN_USED != 0, features.getBoolean("kotlinDetected"))
    assertEquals(flags and Features.JETPACK_COMPOSE != 0, features.getBoolean("composeDetected"))
    assertEquals(kotlin != null, features.getBoolean("kotlinDetected"))
    assertEquals(compose != null, features.getBoolean("composeDetected"))
    assertEquals(kotlin?.extras?.get("Kotlin"), version("kotlinVersion"))
    assertEquals(kotlin?.extras?.get("Gradle"), version("gradleVersion"))
    assertEquals(compose?.version, version("composeVersion"))
    assertEquals(detail[Features.AGP]?.version, version("agpVersion"))
    if (kotlin != null) {
      assertEquals(koin.get<KotlinVersionRepository>().getVersion(name), version("kotlinVersion"))
    }
  }

  @Test
  fun replacingLongerDocumentTruncatesOldContent() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val documents = GlobalContext.get().get<ExportDocumentStore>()
    val target = File.createTempFile("existing-", ".lcapps", context.cacheDir)
    try {
      target.writeText("old document with trailing bytes")
      val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", target)
      writeStagedDocument({ context.cacheDir }, { documents.open(uri) }) { it.write("new".toByteArray()) }
      assertEquals("new", target.readText())
    } finally {
      target.delete()
    }
  }

  @Test
  fun cancellationWaitsForCleanupBeforeAllowingRetry() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val koin = GlobalContext.get()
    val installed = koin.get<InstalledAppRepository>()
    val started = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    val opened = mutableListOf<Uri>()
    val documents = ExportDocumentStore { uri ->
      opened.add(uri)
      ByteArrayOutputStream()
    }
    val blocked = object : InstalledAppRepository by installed {
      override fun getApplicationList(forceUpdate: Boolean): List<PackageInfo> {
        started.complete(Unit)
        check(release.await(10, TimeUnit.SECONDS))
        return emptyList()
      }
    }
    val export = ExportInstalledAppsToUriUseCase(context, documents, koin.get(), koin.get(), blocked, koin.get())
    val model = ExportAppsViewModel(export)
    val first = Uri.parse("content://test/first")
    val second = Uri.parse("content://test/second")
    withTimeout(15000) {
      withContext(Dispatchers.Main) { model.destination(first.toString()) }
      started.await()
      try {
        withContext(Dispatchers.Main) {
          model.cancel()
          model.destination(second.toString())
          assertEquals(ExportAppsDialogState.Cancelling, model.state.value)
        }
      } finally {
        release.countDown()
      }
      model.state.first { it == ExportAppsDialogState.Incomplete(null, empty = false) }
      assertTrue(opened.isEmpty())
      withContext(Dispatchers.Main) { model.destination(second.toString()) }
      val failed = model.state.first { it is ExportAppsDialogState.Incomplete } as ExportAppsDialogState.Incomplete
      assertTrue(failed.empty)
      assertTrue(opened.isEmpty())
    }
    Unit
  }

  @Test
  fun exportsInstalledAppWithMatchingIconAndOrderedProgress() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val koin = GlobalContext.get()
    val source = koin.get<ExportPackageSource>()
    val base = source.query(context.packageName, 0)
    val installed = koin.get<InstalledAppRepository>()
    val single = object : InstalledAppRepository by installed {
      override fun getApplicationList(forceUpdate: Boolean) = listOf(base)
    }
    val bytes = java.io.ByteArrayOutputStream()
    val progress = mutableListOf<Int>()
    val result = LcAppsExporter.export(context, source, koin.get(), single, koin.get(), bytes) { progress.add(it) }
    assertEquals(1, result.appCount)
    assertEquals(listOf(0, 40, 95, 99), progress)
    java.util.zip.ZipInputStream(bytes.toByteArray().inputStream()).use { zip ->
      val icon = zip.nextEntry.name
      val size = zip.readBytes().size
      assertTrue(size > 0)
      assertEquals("apps.json", zip.nextEntry.name)
      val info = org.json.JSONArray(zip.readBytes().decodeToString()).getJSONObject(0).getJSONObject("apkInfo")
      assertEquals(context.packageName, info.getString("packageName"))
      assertEquals(icon, info.getJSONObject("icon").getString("path"))
      assertEquals(size, info.getJSONObject("icon").getInt("size"))
    }
  }

  @Test
  fun oversizedActivityMetadataRetainsActivitiesAndIndependentSigningData() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val koin = GlobalContext.get()
    val source = koin.get<ExportPackageSource>()
    val base = source.query(context.packageName, 0)
    val expected = source.query(context.packageName, PackageManager.GET_ACTIVITIES).activities.orEmpty().map { it.name }
    val calls = mutableListOf<Int>()
    val limited = object : ExportPackageSource by source {
      override fun query(packageName: String, flags: Int): PackageInfo {
        calls.add(flags)
        if (flags == (PackageManager.GET_ACTIVITIES or PackageManager.GET_META_DATA)) {
          throw android.os.TransactionTooLargeException()
        }
        return source.query(packageName, flags)
      }
    }
    val result = buildReport(context, limited, koin.get(), base, IconEntry("icons/test.png", 1), "test", ExportProfiler(1))
    assertTrue(result.partial)
    assertTrue(PackageManager.GET_ACTIVITIES in calls)
    assertTrue(expected.isNotEmpty())
    assertEquals(expected, result.report.apkInfo.components.activities.map { it.name })
    assertTrue(result.report.apkInfo.signatures.certificates.isNotEmpty())
  }
}
