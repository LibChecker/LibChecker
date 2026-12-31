package com.absinthe.libchecker.domain.statistics.chart.usecase

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import com.absinthe.libchecker.data.statistics.AndroidPackageChartSource
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.model.AppInstallSource
import com.absinthe.libchecker.domain.app.model.PackageChangeState
import com.absinthe.libchecker.domain.app.packageinfo.InstalledPackageState
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticNativeOperator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.runBlocking

class BuildApiLevelChartDataUseCaseTest {

  @Test
  fun `uses cached applicationMap before falling back to getPackageInfo`() = runBlocking {
    var getPackageInfoCalls = 0
    val cachedInfo = PackageInfo().apply {
      packageName = "app.cached"
      applicationInfo = ApplicationInfo().apply {
        targetSdkVersion = 35
        minSdkVersion = 26
      }
    }
    val fallbackInfo = PackageInfo().apply {
      packageName = "app.fallback"
      applicationInfo = ApplicationInfo().apply {
        targetSdkVersion = 34
        minSdkVersion = 24
      }
    }
    val repository = object : InstalledAppRepository {
      override val applicationRevision = MutableStateFlow(0L)
      override val packageChanges: SharedFlow<List<PackageChangeState>> = MutableSharedFlow()
      override fun getApplicationList(forceUpdate: Boolean): List<PackageInfo> = listOf(cachedInfo)
      override fun getInstalledPackages(flags: Int): List<PackageInfo> = emptyList()
      override fun getApplicationMap(forceUpdate: Boolean): Map<String, PackageInfo> = mapOf(cachedInfo.packageName to cachedInfo)
      override fun getApplicationCount(forceUpdate: Boolean): Int = 1
      override fun getRandomApplicationInfo(forceUpdate: Boolean): ApplicationInfo? = null
      override fun getApexPackageNames(): Set<String> = emptySet()
      override fun getPackageInfo(
        packageName: String,
        flags: Int,
        resolveFrozenArchiveInfo: Boolean
      ): PackageInfo? {
        getPackageInfoCalls++
        return if (packageName == fallbackInfo.packageName) fallbackInfo else null
      }
      override fun isPackageInstalled(packageName: String): Boolean = true
      override fun isPackagePreinstalled(packageName: String): Boolean = false
      override fun getInstallSource(packageName: String): AppInstallSource? = null
      override fun getPermissions(packageName: String): List<String> = emptyList()
      override fun getPackageState(packageName: String): InstalledPackageState = InstalledPackageState(packageInfo = null, isFrozen = false)
    }

    val items = listOf(
      LCItem("app.cached", "Cached", "1.0", 1L, 0L, 0L, false, 0, 0, 35, 0),
      LCItem("app.fallback", "Fallback", "1.0", 1L, 0L, 0L, false, 0, 0, 34, 0)
    )
    val result = AndroidPackageChartSource(repository).groups(items, StatisticNativeOperator.TARGET_SDK, showSystemApps = true)

    assertEquals(listOf(34, 35), result.keys.toList())
    assertEquals(1, getPackageInfoCalls)
    assertEquals(listOf("app.fallback"), result[34]?.map { it.packageName })
    assertEquals(listOf("app.cached"), result[35]?.map { it.packageName })
  }
}
