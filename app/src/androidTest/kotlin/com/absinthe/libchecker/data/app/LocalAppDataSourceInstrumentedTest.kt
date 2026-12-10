package com.absinthe.libchecker.data.app

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.filters.SdkSuppress
import com.absinthe.libchecker.domain.app.model.PackageChangeState
import com.absinthe.libchecker.domain.app.repository.PackageListLoadException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class LocalAppDataSourceInstrumentedTest {
  @Test
  @SdkSuppress(minSdkVersion = 35)
  fun archivedPackageRemainsVisibleWithoutAnInstalledApk() {
    val archived = object : PackageInfo() {
      override fun getArchiveTimeMillis() = 1L
    }.apply { packageName = "archived" }
    val source = LocalAppDataSource { listOf(archived) }
    assertSame(archived, source.getApplicationMap(false)["archived"])
  }

  @Test
  fun systemApkPathDoesNotProveInstallationAndDisabledAppsStayVisible() {
    fun systemApp(name: String, installed: Boolean) = PackageInfo().apply {
      packageName = name
      applicationInfo = ApplicationInfo().apply {
        sourceDir = "/system/app/$name.apk"
        enabled = false
        flags = ApplicationInfo.FLAG_SYSTEM or if (installed) ApplicationInfo.FLAG_INSTALLED else 0
      }
    }
    val source = LocalAppDataSource { listOf(systemApp("absent", false), systemApp("disabled", true)) }
    assertEquals(setOf("disabled"), source.getApplicationMap(false).keys)
  }

  private fun installed(name: String) = PackageInfo().apply {
    packageName = name
    applicationInfo = ApplicationInfo().apply {
      flags = ApplicationInfo.FLAG_INSTALLED
      sourceDir = "/$name.apk"
    }
  }

  @Test
  fun warmBatchReadsOnlyChangedPackagesAndPublishesTogether() {
    var scans = 0
    var lookups = 0
    lateinit var source: LocalAppDataSource
    source = LocalAppDataSource(readPackage = { name, _ ->
      assertEquals(setOf("old"), source.getApplicationMap(false).keys)
      lookups++
      installed(name)
    }) {
      scans++
      listOf(installed("old"))
    }
    val previous = source.getApplicationMap(false)
    val batch = List(20) { PackageChangeState.Added("app.$it") } + PackageChangeState.Removed("old")
    assertEquals(batch, source.updateApplications(batch))
    assertEquals(1, scans)
    assertEquals(20, lookups)
    assertEquals(setOf("old"), previous.keys)
    assertEquals(20, source.getApplicationCount(false))
    assertEquals(batch.dropLast(1).map { it.packageName }, source.getApplicationList(false).map { it.packageName })
  }

  @Test
  fun failedLookupAndFailedFallbackKeepUnknownRowsAndPublishConfirmedChanges() {
    var scans = 0
    val source = LocalAppDataSource(readPackage = { _, _ -> throw SecurityException() }) {
      if (++scans > 1) throw SecurityException()
      listOf(installed("unknown"), installed("removed"))
    }
    source.getApplicationList(false)
    val removal = PackageChangeState.Removed("removed")
    assertEquals(listOf(removal), source.updateApplications(listOf(PackageChangeState.Replaced("unknown"), removal)))
    assertEquals(setOf("unknown"), source.getApplicationMap(false).keys)
    assertEquals(2, scans)
  }

  @Test
  fun failedRefreshKeepsLastCompleteCacheAndCanRetry() {
    val first = PackageInfo().apply {
      packageName = "first"
      applicationInfo = ApplicationInfo().apply {
        flags = ApplicationInfo.FLAG_INSTALLED
        sourceDir = "/first.apk"
      }
    }
    var scan: () -> List<PackageInfo> = { listOf(first) }
    val source = LocalAppDataSource { scan() }
    val cached = source.getApplicationList(false)
    val failure = SecurityException("Package manager unavailable")
    scan = { throw failure }

    assertSame(
      failure,
      assertThrows(PackageListLoadException::class.java) {
        source.getApplicationList(true)
      }.cause
    )
    assertEquals(cached, source.getApplicationList(false))
    assertEquals(mapOf("first" to first), source.getApplicationMap(false))

    scan = { emptyList() }
    assertEquals(emptyList<PackageInfo>(), source.getApplicationList(true))
    assertEquals(0, source.getApplicationCount(false))
  }
}
