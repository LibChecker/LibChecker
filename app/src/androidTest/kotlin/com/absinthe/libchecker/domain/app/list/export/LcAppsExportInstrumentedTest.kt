package com.absinthe.libchecker.domain.app.list.export

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.settings.model.ExportAppsDialogState
import com.absinthe.libchecker.domain.settings.presentation.ExportAppsViewModel
import java.io.ByteArrayOutputStream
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
  fun cancellationWaitsForCleanupBeforeAllowingRetry() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val koin = GlobalContext.get()
    val installed = koin.get<InstalledAppRepository>()
    val started = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    val deleted = mutableListOf<Uri>()
    val opened = mutableListOf<Uri>()
    val documents = object : ExportDocumentStore {
      override fun open(uri: Uri): ByteArrayOutputStream {
        opened.add(uri)
        return ByteArrayOutputStream()
      }

      override fun delete(uri: Uri) = deleted.add(uri)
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
      withContext(Dispatchers.Main) { model.destination(first) }
      started.await()
      try {
        withContext(Dispatchers.Main) {
          model.cancel()
          model.destination(second)
          assertEquals(ExportAppsDialogState.Cancelling, model.state.value)
        }
      } finally {
        release.countDown()
      }
      model.state.first { it == ExportAppsDialogState.Ready }
      assertEquals(listOf(first), opened)
      assertEquals(listOf(first), deleted)
      withContext(Dispatchers.Main) { model.destination(second) }
      val failed = model.state.first { it is ExportAppsDialogState.Failed } as ExportAppsDialogState.Failed
      assertTrue(failed.empty)
      assertEquals(listOf(first, second), deleted)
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
